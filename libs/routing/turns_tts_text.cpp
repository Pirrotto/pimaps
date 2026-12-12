#include "routing/turns_tts_text.hpp"

#include "routing/route.hpp"
#include "routing/turns.hpp"
#include "routing/turns_sound_settings.hpp"
#include "routing/turns_tts_text_i18n.hpp"

#include "indexer/road_shields_parser.hpp"

#include "platform/measurement_utils.hpp"

#include "base/assert.hpp"
#include "base/string_utils.hpp"

#include <set>
#include <string>

#include <boost/regex.hpp>

namespace routing::turns::sound
{

namespace
{
// PiMaps: languages where a phrase that follows the distance or "then" starts with a small letter ("Tra cinquecento
// metri tieni la destra"). Not German (nouns are capitalised) nor languages without capitals.
bool LowercaseAfterPrefix(std::string const & locale)
{
  static std::set<std::string> const kLocales = {"it", "es", "es-MX", "fr", "pt", "pt-BR", "ca", "ro", "en",
                                                 "nl",  "sv", "da",    "nb", "pl", "cs",    "sk", "hr", "sl"};
  return kLocales.count(locale) > 0;
}

/// PiMaps: |s| ends a sentence (then the next part keeps its capital).
bool EndsSentence(std::string s)
{
  strings::Trim(s);
  return !s.empty() && (s.back() == '.' || s.back() == '!' || s.back() == '?');
}

/// PiMaps: the first letter of |s| in lower case (UTF-8).
void LowerFirstLetter(std::string & s)
{
  if (s.empty())
    return;
  size_t len = 1;
  auto const lead = static_cast<unsigned char>(s[0]);
  if (lead >= 0xF0)
    len = 4;
  else if (lead >= 0xE0)
    len = 3;
  else if (lead >= 0xC0)
    len = 2;
  len = std::min(len, s.size());
  std::string first = s.substr(0, len);
  strings::MakeLowerCaseInplace(first);
  s.replace(0, len, first);
}

template <class TIter>
std::string DistToTextId(TIter begin, TIter end, uint32_t dist, std::string overflowTextId)
{
  TIter const it = std::lower_bound(begin, end, dist, [](auto const & p1, uint32_t p2) { return p1.first < p2; });
  if (it == end)
  {
    if (overflowTextId != "")
      return overflowTextId;
    ASSERT(false, ("notification.m_distanceUnits is not correct."));
    return {};
  }

  if (it != begin)
  {
    // Rounding like 130 -> 100; 135 -> 200 is better than upper bound, IMO.
    auto iPrev = it;
    --iPrev;
    if ((dist - iPrev->first) * 2 < (it->first - dist))
      return iPrev->second;
  }

  return it->second;
}
}  //  namespace

void GetTtsText::SetLocale(std::string const & locale)
{
  m_getCurLang = platform::GetTextByIdFactory(platform::TextSource::TtsSound, locale);
}

void GetTtsText::ForTestingSetLocaleWithJson(std::string const & jsonBuffer, std::string const & locale)
{
  m_getCurLang = platform::ForTestingGetTextByIdFactory(jsonBuffer, locale);
}

/**
 * @brief Modified version of GetFullRoadName in route.cpp.
 * For next street returns "ref; name" .
 * For highway exits (or main roads with exit info) returns "junction:ref; target:ref; target".
 * If no |target| - it will be replaced by |name| of next street.
 * If no |target:ref| - it will be replaced by |ref| of next road.
 * So if link has no info at all, "ref; name" of next will be returned (as for next street).
 *
 * @arg RouteSegment::RoadNameInfo & road - structured info input about the next street
 * @arg std::string & name - semicolon-delimited string output for the TTS engine
 */
void FormatFullRoadName(RouteSegment::RoadNameInfo & road, std::string & name)
{
  name.clear();

  if (auto const & sh = ftypes::GetRoadShields(road.m_ref); !sh.empty())
    road.m_ref = sh[0].m_name;
  if (auto const & sh = ftypes::GetRoadShields(road.m_destination_ref); !sh.empty())
    road.m_destination_ref = sh[0].m_name;

  std::vector<std::string> outArr;

  if (road.HasExitInfo())
  {
    if (!road.m_junction_ref.empty())
      outArr.emplace_back(road.m_junction_ref);

    if (!road.m_destination_ref.empty())
      outArr.emplace_back(road.m_destination_ref);

    if (!road.m_destination.empty())
      outArr.emplace_back(road.m_destination);
    else if (!road.m_name.empty())
      outArr.emplace_back(road.m_name);
  }
  else
  {
    if (!road.m_ref.empty())
      outArr.emplace_back(road.m_ref);
    if (!road.m_name.empty())
      outArr.emplace_back(road.m_name);
  }

  name = strings::JoinStrings(outArr.begin(), outArr.end(), "; ");

  strings::Trim(name);
}

std::string GetTtsText::GetTurnNotification(Notification const & notification) const
{
  std::string const localeKey = GetLocale();
  std::string dirKey = GetDirectionTextId(notification);
  std::string dirStr = GetTextByIdTrimmed(dirKey);
  // PiMaps: a locale without the ramp says the exit with its side; without the side, the plain exit.
  if (dirStr.empty() && (dirKey == "ramp_right" || dirKey == "ramp_left"))
  {
    dirKey = dirKey == "ramp_right" ? "exit_right" : "exit_left";
    dirStr = GetTextByIdTrimmed(dirKey);
  }
  if (dirStr.empty() && (dirKey == "exit_right" || dirKey == "exit_left"))
  {
    dirKey = "exit";
    dirStr = GetTextByIdTrimmed(dirKey);
  }

  if (notification.m_distanceUnits == 0 && !notification.m_useThenInsteadOfDistance &&
      !notification.m_useAtRoundaboutPrefix && notification.m_nextStreetInfo.empty())
  {
    if (notification.m_removeLastDot)
      RemoveLastDot(dirStr);

    return dirStr;
  }

  if (notification.IsPedestrianNotification())
  {
    if (notification.m_useThenInsteadOfDistance && notification.m_turnDirPedestrian == PedestrianDirection::None)
      return {};
  }

  if (notification.m_useThenInsteadOfDistance && notification.m_turnDir == CarDirection::None)
    return {};

  if (dirStr.empty())
    return {};

  std::string prefixStr;
  // Add "Then" prefix if useThenInsteadOfDistance is set, except for the roundabout-entrance
  // reminder case (LeaveRoundAbout at distance 0 without the roundabout prefix) — that's the
  // "take the Nth exit" reminder issued right at the entrance, where "Then" would be wrong.
  if (notification.m_useThenInsteadOfDistance)
  {
    bool const isRoundaboutEntranceReminder = notification.m_turnDir == CarDirection::LeaveRoundAbout &&
                                              notification.m_distanceUnits == 0 &&
                                              !notification.m_useAtRoundaboutPrefix;
    if (!isRoundaboutEntranceReminder)
    {
      prefixStr = GetTextByIdTrimmed("then");
      if (localeKey != "ja")
        prefixStr.push_back(' ');
    }
  }

  std::string distStr;
  if (notification.m_distanceUnits > 0)
    distStr =
        GetTextByIdTrimmed(GetDistanceUntilTextId(notification.m_distanceUnits, notification.m_lengthUnits, false));

  // For T-junction turns, "At the end of the road, ..." replaces the distance phrase.
  if (notification.m_useAtEndOfRoadPrefix)
  {
    std::string endOfRoadStr = GetTextByIdTrimmed("at_the_end_of_the_road");
    if (!endOfRoadStr.empty())
      distStr = std::move(endOfRoadStr);
  }

  // "At the roundabout, take the Nth exit" — distance moves into the prefix so it reads
  // naturally as "In 500 meters, at the roundabout, take the Nth exit".
  // PiMaps (dev-44: "Tra trecento metri entra nella rotonda. Prendi la terza uscita."): one phrase, "alla rotonda prendi
  // la terza uscita" ("Poi alla rotonda successiva ..." after "then"); the phrase of today if the locale lacks it.
  bool atRoundaboutOnePhrase = false;
  if (notification.m_useAtRoundaboutPrefix && dirKey.rfind("take_the_", 0) == 0)
  {
    std::string const pattern =
        GetTextByIdTrimmed(notification.m_useThenInsteadOfDistance ? "at_next_roundabout_take_exit"
                                                                   : "at_roundabout_take_exit");
    if (pattern.find("%1$s") != std::string::npos)
    {
      std::string exitStr = dirStr;
      RemoveLastDot(exitStr);
      LowerFirstLetter(exitStr);
      char ttsOut[512];
      std::snprintf(ttsOut, std::size(ttsOut), pattern.c_str(), exitStr.c_str());
      dirStr = ttsOut;
      atRoundaboutOnePhrase = true;
    }
  }

  if (notification.m_useAtRoundaboutPrefix)
  {
    if (!distStr.empty())
    {
      prefixStr += distStr;
      if (localeKey != "ja")
        prefixStr.push_back(' ');
      distStr.clear();
    }
    std::string atRoundaboutStr = atRoundaboutOnePhrase ? std::string() : GetTextByIdTrimmed("enter_the_roundabout");
    if (!atRoundaboutStr.empty())
    {
      if (!prefixStr.empty() && !EndsSentence(prefixStr) && LowercaseAfterPrefix(localeKey))
        LowerFirstLetter(atRoundaboutStr);
      if (localeKey != "ja")
        atRoundaboutStr.push_back(' ');
      prefixStr += atRoundaboutStr;
    }
  }

  // Get a string like 245; CA 123; Highway 99; San Francisco
  // In the future we could use the full RoadNameInfo struct to do some nice formatting.
  std::string streetOut;
  RouteSegment::RoadNameInfo nsi = notification.m_nextStreetInfo;  // extract non-const
  FormatFullRoadName(nsi, streetOut);

  if (!streetOut.empty())
  {
    // We're going to pronounce the street name.

    // Replace any full-stop characters (in between sub-instructions) to make TTS flow better.
    // Full stops are: . (Period) or 。 (East Asian) or । (Hindi)
    RemoveLastDot(distStr);

    // If the turn direction with the key +_street exists for this locale, and isn't "NULL",
    // use it (like make_a_right_turn_street)
    std::string dirStreetStr = atRoundaboutOnePhrase ? std::string() : GetTextByIdTrimmed(dirKey + "_street");
    if (!dirStreetStr.empty() && dirStreetStr != "NULL")
      dirStr = std::move(dirStreetStr);

    // Normally use "onto" for "turn right onto Main St" unless it's "NULL"
    std::string ontoStr = GetTextByIdTrimmed("onto");
    if (ontoStr == "NULL")
      ontoStr.clear();

    // If the nextStreetInfo has an exit number, we'll announce it
    if (!notification.m_nextStreetInfo.m_junction_ref.empty() && dirKey.rfind("ramp_", 0) != 0)
    {
      // Try to get a specific "take exit #" phrase and its associated "onto" phrase (if any)
      std::string dirExitStr = GetTextByIdTrimmed("take_exit_number");
      if (!dirExitStr.empty())
      {
        dirStr = std::move(dirExitStr);
        ontoStr.clear();  // take_exit_number overwrites "onto"
      }
    }

    // Same as above but for dirStr instead of distStr
    RemoveLastDot(dirStr);

    // PiMaps: no capital in the middle of the phrase.
    if (LowercaseAfterPrefix(localeKey))
    {
      if (!prefixStr.empty() && !EndsSentence(prefixStr))
        LowerFirstLetter(distStr);
      if (distStr.empty() ? (!prefixStr.empty() && !EndsSentence(prefixStr)) : !EndsSentence(distStr))
        LowerFirstLetter(dirStr);
    }

    std::string distDirOntoStreetStr = GetTextByIdTrimmed("dist_direction_onto_street");
    // only load populate _street_verb if _street exists and isn't "NULL"
    // may also need to handle a lack of a $5 position in the formatter string
    std::string dirVerb;
    if (!dirStreetStr.empty() && dirStreetStr != "NULL")
    {
      dirVerb = GetTextByIdTrimmed(dirKey + "_street_verb");
      if (dirVerb == "NULL")
        dirVerb.clear();
    }

    if (localeKey == "hu")
    {
      HungarianBaseWordTransform(streetOut);  // modify streetOut's last letter if it's a vowel

      // adjust the -re suffix in the formatter string based on last-word vowels
      uint8_t hungarianism = CategorizeHungarianLastWordVowels(streetOut);

      if (hungarianism == 1)
        strings::ReplaceLast(distDirOntoStreetStr, "-re", "re");  // just remove hyphenation
      else if (hungarianism == 2)
        strings::ReplaceLast(distDirOntoStreetStr, "-re", "ra");  // change re to ra without hyphen
      else
        strings::ReplaceLast(distDirOntoStreetStr, "-re", "");  // clear it

      // if the first pronounceable character of the street is a vowel, use "az" instead of "a"
      // 1, 5, and 1000 start with vowels but not 10 or 100 (numbers are combined as in English: 5*, 5**, 1*, 1**, 1***,
      // etc)
      static boost::regex const rHun("^[5aeiouyáéíóúöüőű]|^1$|^1[^\\d]|^1\\d\\d\\d[^\\d]",
                                     boost::regex_constants::icase);
      boost::smatch ma;
      if (boost::regex_search(streetOut, ma, rHun) && ma.size() > 0)
      {
        if (ontoStr == "a")
          ontoStr.push_back('z');
        if (dirStr == "Hajtson ki a")
          dirStr.push_back('z');
      }
    }

    char ttsOut[1024];
    std::snprintf(ttsOut, std::size(ttsOut), distDirOntoStreetStr.c_str(),
                  distStr.c_str(),    // in 100 feet
                  dirStr.c_str(),     // turn right / take exit
                  ontoStr.c_str(),    // onto / null
                  streetOut.c_str(),  // Main Street / 543:: M4: Queens Parkway, London
                  dirVerb.c_str()     // (optional "turn right" verb)
    );

    // remove floating punctuation
    static boost::regex const rP(" [,\\.:;]+ ");
    std::string cleanOut = boost::regex_replace(std::string(ttsOut), rP, " ");
    // remove repetitious spaces or colons
    static boost::regex const rS("[ :]{2,99}");
    cleanOut = boost::regex_replace(cleanOut, rS, " ");
    // trim leading spaces
    strings::Trim(cleanOut);

    return prefixStr + cleanOut;
  }

  // PiMaps: no capital in the middle of the phrase ("Poi tra cento metri gira a destra").
  if (LowercaseAfterPrefix(localeKey))
  {
    if (!prefixStr.empty() && !EndsSentence(prefixStr))
      LowerFirstLetter(distStr);
    if (distStr.empty() ? (!prefixStr.empty() && !EndsSentence(prefixStr)) : !EndsSentence(distStr))
      LowerFirstLetter(dirStr);
  }

  std::string out;
  if (!distStr.empty())
  {
    // add distance and/or space only if needed, for appropriate languages
    if (localeKey != "ja")
      out = prefixStr + distStr + " " + dirStr;
    else
      out = prefixStr + distStr + dirStr;
  }
  else
  {
    out = prefixStr + dirStr;
  }

  if (notification.m_removeLastDot)
    RemoveLastDot(out);

  return out;
}

std::string GetTtsText::GetRecalculatingNotification() const
{
  return GetTextById("route_recalculating");
}

std::string GetTtsText::GetOffRouteNotification(uint32_t distanceUnits, measurement_utils::Units lengthUnits) const
{
  char ttsOut[100];
  std::string notRecalculatingMessage = GetTextById("route_not_recalculating");
  std::snprintf(ttsOut, std::size(ttsOut), notRecalculatingMessage.c_str(),
                GetTextById(GetDistanceFromTextId(distanceUnits, lengthUnits, true)).c_str());
  return ttsOut;
}

std::string GetTtsText::GetSpeedCameraNotification() const
{
  return GetTextById("unknown_camera");
}

std::string GetTtsText::GetContinueForNotification(uint32_t kilometers) const
{
  std::string const pattern = GetTextByIdTrimmed("continue_for");
  std::string const dist = GetTextByIdTrimmed("dist_" + strings::to_string(kilometers) + "_kilometers");
  if (pattern.empty() || dist.empty())
    return {};
  char ttsOut[200];
  std::snprintf(ttsOut, std::size(ttsOut), pattern.c_str(), dist.c_str());
  return ttsOut;
}

std::string GetTtsText::GetLocale() const
{
  if (m_getCurLang == nullptr)
  {
    ASSERT(false, ());
    return {};
  }
  return m_getCurLang->GetLocale();
}

std::string GetTtsText::GetTextByIdTrimmed(std::string const & textId) const
{
  std::string out = GetTextById(textId);
  strings::Trim(out);
  return out;
}

std::string GetTtsText::GetTextById(std::string const & textId) const
{
  ASSERT(!textId.empty(), ());

  if (m_getCurLang == nullptr)
  {
    ASSERT(false, ());
    return {};
  }
  return (*m_getCurLang)(textId);
}

std::string GetDistanceUntilTextId(uint32_t distanceUnits, measurement_utils::Units lengthUnits, bool allowOverflow)
{
  switch (lengthUnits)
  {
  case measurement_utils::Units::Metric:
    return DistToTextId(GetAllSoundedDistUntilMeters().cbegin(), GetAllSoundedDistUntilMeters().cend(), distanceUnits,
                        allowOverflow ? "in_over_3_kilometers" : "");
  case measurement_utils::Units::Imperial:
    return DistToTextId(GetAllSoundedDistUntilFeet().cbegin(), GetAllSoundedDistUntilFeet().cend(), distanceUnits,
                        allowOverflow ? "in_over_2_miles" : "");
  }
  UNREACHABLE();
  return {};
}

std::string GetDistanceFromTextId(uint32_t distanceUnits, measurement_utils::Units lengthUnits, bool allowOverflow)
{
  switch (lengthUnits)
  {
  case measurement_utils::Units::Metric:
    return DistToTextId(GetAllSoundedDistFromMeters().cbegin(), GetAllSoundedDistFromMeters().cend(), distanceUnits,
                        allowOverflow ? "from_over_3_kilometers" : "");
  case measurement_utils::Units::Imperial:
    return DistToTextId(GetAllSoundedDistFromFeet().cbegin(), GetAllSoundedDistFromFeet().cend(), distanceUnits,
                        allowOverflow ? "from_over_2_miles" : "");
  }
  ASSERT(false, ());
  return {};
}

std::string GetRoundaboutTextId(Notification const & notification)
{
  if (notification.m_turnDir != CarDirection::LeaveRoundAbout)
  {
    ASSERT(false, ());
    return {};
  }

  // "Take the Nth exit" is used either as a chained "Then. Take the third exit." instruction
  // (m_useThenInsteadOfDistance) or as an advance "In 500 meters, at the roundabout, take the
  // third exit." instruction (m_useAtRoundaboutPrefix).
  if (!notification.m_useAtRoundaboutPrefix && !notification.m_alwaysUseRoundaboutExitNumbers &&
      !notification.m_useThenInsteadOfDistance)
    return "leave_the_roundabout";  // Notification just before leaving a roundabout.

  static constexpr uint8_t kMaxSoundedExit = 11;
  if (notification.m_exitNum == 0 || notification.m_exitNum > kMaxSoundedExit)
    return "leave_the_roundabout";

  return "take_the_" + strings::to_string(static_cast<int>(notification.m_exitNum)) + "_exit";
}

std::string GetYouArriveTextId(Notification const & notification)
{
  if (!notification.IsPedestrianNotification() && notification.m_turnDir != CarDirection::ReachedYourDestination)
  {
    ASSERT(false, ());
    return {};
  }

  if (notification.IsPedestrianNotification() &&
      notification.m_turnDirPedestrian != PedestrianDirection::ReachedYourDestination)
  {
    ASSERT(false, ());
    return {};
  }

  if (notification.m_distanceUnits != 0 || notification.m_useThenInsteadOfDistance)
    return "destination";
  return "you_have_reached_the_destination";
}

std::string GetDirectionTextId(Notification const & notification)
{
  if (notification.IsPedestrianNotification())
  {
    switch (notification.m_turnDirPedestrian)
    {
    case PedestrianDirection::GoStraight: return "go_straight";
    case PedestrianDirection::TurnRight: return "make_a_right_turn";
    case PedestrianDirection::TurnLeft: return "make_a_left_turn";
    case PedestrianDirection::ReachedYourDestination: return GetYouArriveTextId(notification);
    case PedestrianDirection::None:
    case PedestrianDirection::Count: ASSERT(false, (notification)); return {};
    }
  }

  switch (notification.m_turnDir)
  {
  case CarDirection::GoStraight: return "go_straight";
  case CarDirection::TurnRight: return "make_a_right_turn";
  case CarDirection::TurnSharpRight: return "make_a_sharp_right_turn";
  case CarDirection::TurnSlightRight: return "make_a_slight_right_turn";
  case CarDirection::TurnLeft: return "make_a_left_turn";
  case CarDirection::TurnSharpLeft: return "make_a_sharp_left_turn";
  case CarDirection::TurnSlightLeft: return "make_a_slight_left_turn";
  case CarDirection::UTurnLeft:
  case CarDirection::UTurnRight: return "make_a_u_turn";
  case CarDirection::EnterRoundAbout: return "enter_the_roundabout";
  case CarDirection::LeaveRoundAbout: return GetRoundaboutTextId(notification);
  case CarDirection::ReachedYourDestination: return GetYouArriveTextId(notification);
  // PiMaps: the exit with its side ("Take the exit on the right"), "exit" if the locale lacks it.
  case CarDirection::ExitHighwayToLeft: return notification.m_ramp ? "ramp_left" : "exit_left";
  case CarDirection::ExitHighwayToRight: return notification.m_ramp ? "ramp_right" : "exit_right";
  case CarDirection::StayOnRoundAbout:
  case CarDirection::StartAtEndOfStreet:
  case CarDirection::None:
  case CarDirection::Count: ASSERT(false, ()); return {};
  }
  ASSERT(false, ());
  return {};
}
}  // namespace routing::turns::sound
