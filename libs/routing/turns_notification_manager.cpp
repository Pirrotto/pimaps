#include "routing/turns_notification_manager.hpp"

#include "platform/measurement_utils.hpp"

#include "base/assert.hpp"
#include "base/logging.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <vector>

namespace routing
{
namespace turns
{
namespace sound
{

namespace
{
// If the distance between two sequential turns is less than kDistanceNotifyThresholdM
// the notification will *not* append second distance, (like "In 500 meters. Turn left. Then. Turn right.")
double constexpr kDistanceNotifyThresholdM = 80.0;

// Returns true if the closest turn is an entrance to a roundabout and the second is
// an exit form a roundabout.
// Note. There are some cases when another turn (besides an exit from roundabout)
// follows an entrance to a roundabout. It could happened in case of turns inside a roundabout.
// Returns false otherwise.
bool IsClassicEntranceToRoundabout(routing::turns::TurnItemDist const & firstTurn,
                                   routing::turns::TurnItemDist const & secondTurn)
{
  return firstTurn.m_turnItem.m_turn == routing::turns::CarDirection::EnterRoundAbout &&
         secondTurn.m_turnItem.m_turn == routing::turns::CarDirection::LeaveRoundAbout;
}
}  // namespace

// Defined in turns_tts_text.cpp: the street name as it is said ("ref; name" or the exit's "junction; ref; dest").
void FormatFullRoadName(RouteSegment::RoadNameInfo & road, std::string & name);

// static
std::string NotificationManager::VoiceLogText(std::string text, RouteSegment::RoadNameInfo const & streetInfo)
{
  std::vector<std::string> names = {streetInfo.m_name, streetInfo.m_ref, streetInfo.m_destination,
                                    streetInfo.m_destination_ref, streetInfo.m_junction_ref};
  RouteSegment::RoadNameInfo copy = streetInfo;
  std::string full;
  FormatFullRoadName(copy, full);
  names.push_back(full);
  names.push_back(copy.m_ref);
  names.push_back(copy.m_destination_ref);
  // Longest first, so a name is not left half replaced by a shorter one inside it.
  std::sort(names.begin(), names.end(), [](auto const & a, auto const & b) { return a.size() > b.size(); });
  for (auto const & name : names)
  {
    if (name.empty())
      continue;
    for (size_t pos = text.find(name); pos != std::string::npos; pos = text.find(name, pos + 5))
      text.replace(pos, name.size(), "<via>");
  }
  return text;
}

void NotificationManager::LogSpoken(std::vector<std::string> const & notifications, TurnItemDist const * turn,
                                    RouteSegment::RoadNameInfo const & streetInfo) const
{
  long const kmh = std::lround(m_speedMetersPerSecond * 3.6);
  for (auto const & n : notifications)
  {
    if (turn)
      LOG(LINFO, ("Voice:", VoiceLogText(n, streetInfo), "| turn", DebugPrint(turn->m_turnItem.m_turn), "idx",
                  turn->m_turnItem.m_index, "at", std::lround(turn->m_distMeters), "m,", kmh, "km/h"));
    else
      LOG(LINFO, ("Voice:", VoiceLogText(n, streetInfo), "| turn none,", kmh, "km/h"));
  }
}

NotificationManager::NotificationManager()
  : m_enabled(false)
  , m_speedMetersPerSecond(0.0)
  , m_settings(8 /* m_startBeforeSecondsVehicle */, 35 /* m_minStartBeforeMetersVehicle */,
               150 /* m_maxStartBeforeMetersVehicle */, 170, /* m_minDistToSayNotificationMeters */
               8 /* m_startBeforeSecondsPedestrian */, 15 /* m_minStartBeforeMetersPedestrian */,
               25 /* m_maxStartBeforeMetersPedestrian */)
  , m_nextTurnNotificationProgress(PronouncedNotification::Nothing)
  , m_turnNotificationWithThen(false)
  , m_nextTurnIndex(0)
  , m_secondTurnNotification(CarDirection::None)
  , m_secondTurnNotificationIndex(0)
{
  m_piMapsVoice = true;
}

// static
NotificationManager NotificationManager::CreateNotificationManagerForTesting(
    uint32_t startBeforeSeconds, uint32_t minStartBeforeMeters, uint32_t maxStartBeforeMeters,
    uint32_t minDistToSayNotificationMeters, measurement_utils::Units lengthUnits, std::string const & engShortJson,
    uint32_t notificationTimeSecond, double speedMeterPerSecond)
{
  NotificationManager notificationManager;
  // Upstream tests check the upstream voice; PiMaps tests turn PiMaps' on.
  notificationManager.m_piMapsVoice = false;
  notificationManager.m_settings =
      Settings(startBeforeSeconds, minStartBeforeMeters, maxStartBeforeMeters, minDistToSayNotificationMeters,
               startBeforeSeconds, minStartBeforeMeters, maxStartBeforeMeters);
  notificationManager.Enable(true);
  notificationManager.SetLengthUnits(lengthUnits);
  notificationManager.m_getTtsText.ForTestingSetLocaleWithJson(engShortJson, "en");
  notificationManager.m_settings.ForTestingSetNotificationTimeSecond(notificationTimeSecond);
  notificationManager.Reset();
  notificationManager.SetSpeedMetersPerSecond(speedMeterPerSecond);

  return notificationManager;
}

std::string NotificationManager::GenerateTurnText(uint32_t distanceUnits, uint8_t exitNum,
                                                  bool useThenInsteadOfDistance, TurnItem const & turn,
                                                  RouteSegment::RoadNameInfo const & nextStreetInfo,
                                                  bool useAtRoundaboutPrefix) const
{
  auto const lengthUnits = m_settings.GetLengthUnits();

  // PiMaps: a slight exit from a road that is not a motorway or trunk is said "keep right/left".
  CarDirection sayAs = turn.m_turn;
  if (turn.m_voiceKeepSide && turn.m_turn == CarDirection::ExitHighwayToRight)
    sayAs = CarDirection::TurnSlightRight;
  else if (turn.m_voiceKeepSide && turn.m_turn == CarDirection::ExitHighwayToLeft)
    sayAs = CarDirection::TurnSlightLeft;
  Notification notif{distanceUnits, exitNum, useThenInsteadOfDistance, sayAs, lengthUnits};
  notif.m_useAtRoundaboutPrefix = useAtRoundaboutPrefix;
  notif.m_ramp = turn.m_voiceRamp;
  if (turn.m_turn == CarDirection::None)
    notif.m_turnDirPedestrian = turn.m_pedestrianTurn;

  // https://github.com/organicmaps/organicmaps/issues/6146
  if (turn.m_turn != CarDirection::EnterRoundAbout)
    notif.m_nextStreetInfo = nextStreetInfo;

  // T-junction prefix replaces the distance in advance notifications only.
  if (turn.m_isEndOfRoad && distanceUnits > 0)
    notif.m_useAtEndOfRoadPrefix = true;

  return m_getTtsText.GetTurnNotification(notif);
}

std::string NotificationManager::GenerateRecalculatingText() const
{
  return m_getTtsText.GetRecalculatingNotification();
}

std::string NotificationManager::GenerateOffRouteText(uint32_t distanceMeters) const
{
  double const distanceUnits = m_settings.ConvertMetersToUnits(distanceMeters);

  return m_getTtsText.GetOffRouteNotification(distanceUnits, m_settings.GetLengthUnits());
}

std::string NotificationManager::GenerateSpeedCameraText() const
{
  return m_getTtsText.GetSpeedCameraNotification();
}

std::string NotificationManager::GenerateRoundaboutNotification(TurnItemDist const & entranceTurn,
                                                                TurnItemDist const & exitTurn,
                                                                RouteSegment::RoadNameInfo const & nextStreetInfo)
{
  if (m_nextTurnIndex != entranceTurn.m_turnItem.m_index)
  {
    m_nextTurnNotificationProgress = PronouncedNotification::Nothing;
    m_nextTurnIndex = entranceTurn.m_turnItem.m_index;
  }

  auto const lengthUnits = m_settings.GetLengthUnits();
  uint32_t const distanceToPronounceNotificationM =
      m_settings.ComputeDistToPronounceDistM(m_speedMetersPerSecond, false /* pedestrian */);

  if (m_nextTurnNotificationProgress == PronouncedNotification::Nothing)
  {
    if (!m_settings.TooCloseForFisrtNotification(entranceTurn.m_distMeters))
    {
      uint32_t const startPronounceDistMeters =
          m_settings.ComputeTurnDistanceM(m_speedMetersPerSecond) + distanceToPronounceNotificationM;
      if (entranceTurn.m_distMeters < startPronounceDistMeters)
      {
        if (m_turnNotificationWithThen)
        {
          FastForwardFirstTurnNotification();
        }
        else
        {
          double const distToPronounceMeters = entranceTurn.m_distMeters - distanceToPronounceNotificationM;
          if (distToPronounceMeters < 0)
          {
            FastForwardFirstTurnNotification();
            return {};
          }

          // First (advance) notification: "In X meters, at the roundabout, take the Nth exit [onto Street]".
          double const distToPronounceUnits = m_settings.ConvertMetersToUnits(distToPronounceMeters);
          uint32_t const roundedDistToPronounceUnits = m_settings.RoundByPresetSoundedDistancesUnits(distToPronounceUnits);
          m_nextTurnNotificationProgress = PronouncedNotification::First;
          return m_getTtsText.GetTurnNotification(
              {roundedDistToPronounceUnits, static_cast<uint8_t>(exitTurn.m_turnItem.m_exitNum),
               false /* useThenInsteadOfDistance */, CarDirection::LeaveRoundAbout, lengthUnits, nextStreetInfo,
               true /* useAtRoundaboutPrefix */});
        }
      }
    }
    else
    {
      m_nextTurnNotificationProgress = PronouncedNotification::First;
      FastForwardFirstTurnNotification();
    }
    return {};
  }

  if (m_nextTurnNotificationProgress == PronouncedNotification::First &&
      entranceTurn.m_distMeters < distanceToPronounceNotificationM)
  {
    m_nextTurnNotificationProgress = PronouncedNotification::Second;
    FastForwardFirstTurnNotification();
    // Reminder at entrance: "Take the Nth exit [onto Street]". useThenInsteadOfDistance routes
    // GetRoundaboutTextId to the "take_the_N_exit" key; the "Then" word itself is suppressed for
    // this specific case (LeaveRoundAbout + distance 0 + no roundabout prefix) inside GetTurnNotification.
    return m_getTtsText.GetTurnNotification(
        {0 /* distanceUnits */, static_cast<uint8_t>(exitTurn.m_turnItem.m_exitNum),
         true /* useThenInsteadOfDistance */, CarDirection::LeaveRoundAbout, lengthUnits, nextStreetInfo,
         false /* useAtRoundaboutPrefix */});
  }
  return {};
}

std::string NotificationManager::GenerateFollowingTurnSound(std::vector<TurnItemDist> const & turns,
                                                            size_t followingIdx,
                                                            RouteSegment::RoadNameInfo const & nextStreetInfo,
                                                            bool useThenPrefix) const
{
  ASSERT_GREATER(followingIdx, 0, ());
  if (turns.size() <= followingIdx)
    return {};

  TurnItemDist const & followingTurn = turns[followingIdx];
  double distBetweenTurnsMeters = followingTurn.m_distMeters - turns[followingIdx - 1].m_distMeters;
  ASSERT_GREATER_OR_EQUAL(distBetweenTurnsMeters, 0, ());
  // PiMaps: one phrase with "then" only for maneuvers closer than kThenMaxGapM.
  if (distBetweenTurnsMeters > (m_piMapsVoice ? kThenMaxGapM : kSecondTurnThresholdDistM))
    return {};
  // PiMaps (dev-44: "Keep right. Then keep right."): "then" only before a real maneuver.
  if (m_piMapsVoice && !IsRealManeuver(followingTurn.m_turnItem))
    return {};

  if (distBetweenTurnsMeters < kDistanceNotifyThresholdM)
  {
    // Don't pronounce distance because of immediate "Then".
    distBetweenTurnsMeters = 0;
  }

  // If the following turn is itself a roundabout entrance with an exit, announce it as
  // "Then at the roundabout, take the Xth exit" instead of "Then enter the roundabout".
  if (turns.size() > followingIdx + 1 && IsClassicEntranceToRoundabout(followingTurn, turns[followingIdx + 1]))
  {
    // The following roundabout's exit street name is not threaded through this layer.
    return m_getTtsText.GetTurnNotification(
        {0 /* distanceUnits */, static_cast<uint8_t>(turns[followingIdx + 1].m_turnItem.m_exitNum),
         useThenPrefix /* useThenInsteadOfDistance */, CarDirection::LeaveRoundAbout, m_settings.GetLengthUnits(),
         RouteSegment::RoadNameInfo{}, true /* useAtRoundaboutPrefix */});
  }

  return GenerateTurnText(m_settings.ConvertMetersToUnits(distBetweenTurnsMeters), followingTurn.m_turnItem.m_exitNum,
                          useThenPrefix /* useThenInsteadOfDistance */, followingTurn.m_turnItem, nextStreetInfo);
}

void NotificationManager::GenerateTurnNotifications(std::vector<TurnItemDist> const & turns,
                                                    std::vector<std::string> & turnNotifications)
{
  GenerateTurnNotifications(turns, turnNotifications, RouteSegment::RoadNameInfo{});
}

void NotificationManager::GenerateTurnNotifications(std::vector<TurnItemDist> const & allTurns,
                                                    std::vector<std::string> & turnNotifications,
                                                    RouteSegment::RoadNameInfo const & nextStreetInfo)
{
  // The screen shows every turn.
  m_secondTurnNotification = GenerateSecondTurnNotification(allTurns);

  turnNotifications.clear();
  m_hasVoicedTurn = false;
  if (!m_enabled || allTurns.empty())
    return;

  // PiMaps: the voice skips the turns marked silent (straight or slight on the same road, past a ramp, repeated).
  std::vector<TurnItemDist> turns;
  turns.reserve(allTurns.size());
  for (auto const & t : allTurns)
  {
    if (t.m_turnItem.m_voiceSilence == VoiceSilence::None)
    {
      turns.push_back(t);
      continue;
    }
    if (&t == &allTurns.front() && m_lastSilentLoggedIndex != t.m_turnItem.m_index)
    {
      m_lastSilentLoggedIndex = t.m_turnItem.m_index;
      LOG(LDEBUG, ("Voice: silent", DebugPrint(t.m_turnItem.m_turn), "idx", t.m_turnItem.m_index, ", reason",
                   DebugPrint(t.m_turnItem.m_voiceSilence)));
    }
  }
  if (turns.empty())
    return;
  if (m_piMapsVoice)
  {
    size_t const dropped = DropFillersBeforeDueManeuver(turns);
    if (dropped > 0 && m_lastDropLoggedIndex != turns.front().m_turnItem.m_index)
    {
      m_lastDropLoggedIndex = turns.front().m_turnItem.m_index;
      LOG(LDEBUG, ("Voice:", dropped, "filler turns before", DebugPrint(turns.front().m_turnItem.m_turn), "idx",
                   turns.front().m_turnItem.m_index, "not said, it is due"));
    }
  }
  // The phrases below are about this turn (the "Voice:" log line).
  m_voicedTurn = turns.front();
  m_hasVoicedTurn = true;

  // PiMaps: right after a maneuver said at the turn, if the next one is far, once "Continue for X km"; then nothing
  // until the next maneuver's notice.
  if (m_piMapsVoice && m_nextTurnIndex != 0 && turns.front().m_turnItem.m_index != m_nextTurnIndex &&
      m_nextTurnNotificationProgress == PronouncedNotification::Second && !m_turnNotificationWithThen &&
      IsContinueForWorthSaying(
          turns.front().m_distMeters,
          GetVoiceNoticesM(GetVoiceRoadType(turns.front().m_turnItem.m_fromMainRoad, m_speedMetersPerSecond),
                           turns.front().m_turnItem.m_turn)
              .front(),
          m_speedMetersPerSecond) &&
      m_settings.GetLengthUnits() == measurement_utils::Units::Metric &&
      (m_lastPhraseAtSec < 0.0 || NowSec() - m_lastPhraseAtSec >= kPhraseMinGapSec))
  {
    m_nextTurnIndex = turns.front().m_turnItem.m_index;
    m_nextTurnNotificationProgress = PronouncedNotification::Nothing;
    m_noticesSaid = 0;
    std::string text = m_getTtsText.GetContinueForNotification(RoundContinueForKm(turns.front().m_distMeters));
    if (!text.empty())
    {
      turnNotifications.emplace_back(std::move(text));
      m_lastPhraseAtSec = NowSec();
      return;
    }
  }

  TurnItemDist const & firstTurn = turns.front();

  // Classic roundabout pattern: announce "In X meters, at the roundabout, take the Nth exit
  // [onto Street]" as a single combined notification, instead of separately announcing the
  // entrance ("Enter the roundabout") followed by the exit ("Then take the Nth exit").
  bool const isClassicRoundabout = turns.size() >= 2 && IsClassicEntranceToRoundabout(firstTurn, turns[1]);
  if (isClassicRoundabout)
  {
    TurnItemDist const & exitTurn = turns[1];

    // If a third turn follows shortly after the roundabout exit, skip the exit street name —
    // we'll announce it with the chained third turn instead.
    bool hasCloseThirdTurn = false;
    double distFromExitToThirdTurnM = 0.0;
    if (turns.size() >= 3)
    {
      distFromExitToThirdTurnM = turns[2].m_distMeters - exitTurn.m_distMeters;
      hasCloseThirdTurn = distFromExitToThirdTurnM <= kSecondTurnThresholdDistM;
    }
    RouteSegment::RoadNameInfo const & roundaboutStreetInfo =
        hasCloseThirdTurn ? RouteSegment::RoadNameInfo{} : nextStreetInfo;

    std::string notification = GenerateRoundaboutNotification(firstTurn, exitTurn, roundaboutStreetInfo);
    if (m_nextTurnNotificationProgress == PronouncedNotification::Nothing)
      return;
    bool const hasNotification = !notification.empty();
    if (hasNotification)
      turnNotifications.emplace_back(std::move(notification));

    if (hasCloseThirdTurn && hasNotification)
    {
      std::string thirdNotification =
          GenerateFollowingTurnSound(turns, 2 /* followingIdx */, nextStreetInfo, true /* useThenPrefix */);
      if (!thirdNotification.empty())
      {
        // Concatenate to avoid a TTS pause between the two instructions.
        turnNotifications.back() += " " + thirdNotification;
        // The turn after the roundabout exit has been said. When it becomes the closest
        // turn its own first notification is skipped.
        m_turnNotificationWithThen = true;
      }
    }
    if (m_piMapsVoice && !turnNotifications.empty())
      m_lastPhraseAtSec = NowSec();
    return;
  }

  // LeaveRoundAbout as the nearest turn — we're inside the roundabout, past the entrance.
  if (firstTurn.m_turnItem.m_turn == CarDirection::LeaveRoundAbout)
  {
    static constexpr double kSmallRoundaboutExitDistM = 60.0;

    if (m_nextTurnIndex != firstTurn.m_turnItem.m_index)
    {
      m_nextTurnNotificationProgress = PronouncedNotification::Nothing;
      m_nextTurnIndex = firstTurn.m_turnItem.m_index;
    }

    if (firstTurn.m_distMeters < kSmallRoundaboutExitDistM)
    {
      // Small roundabout: the exit instruction would reach the user after they have already left, so
      // it's suppressed. A turn shortly after the exit still has to
      // be announced, and here there is no exit notification left to chain it to with "Then".
      //
      // Clearing m_turnNotificationWithThen would let a turn that was already chained to the
      // roundabout instruction be announced a second time. 

      bool const followingTurnAnnounced =
          m_turnNotificationWithThen || m_nextTurnNotificationProgress == PronouncedNotification::Second;
      m_nextTurnNotificationProgress = PronouncedNotification::Second;
      if (followingTurnAnnounced)
        return;

      std::string followingNotification = GenerateFollowingTurnSound(
          turns, 1 /* followingIdx */, RouteSegment::RoadNameInfo{}, false /* useThenPrefix */);
      if (followingNotification.empty())
        return;

      turnNotifications.emplace_back(std::move(followingNotification));
      m_turnNotificationWithThen = true;
      if (m_piMapsVoice)
        m_lastPhraseAtSec = NowSec();
      return;
    }

    // Large roundabout: the exit is far enough to still be worth calling out
    // The advance instruction was already given as "In X meters, at the roundabout, take
    // the Nth exit", skip distance-prefixed "In X meters, exit the roundabout" 

    if (m_nextTurnNotificationProgress == PronouncedNotification::Nothing)
      FastForwardFirstTurnNotification();
  }

  // When another turn follows closely, the street name belongs to that turn rather than to a
  // roundabout exit

  bool hasCloseSecondTurn = false;
  if (turns.size() >= 2)
  {
    ASSERT_LESS_OR_EQUAL(firstTurn.m_distMeters, turns[1].m_distMeters, ());
    hasCloseSecondTurn = turns[1].m_distMeters - firstTurn.m_distMeters <= kSecondTurnThresholdDistM;
  }
  bool const skipFirstTurnStreetName =
      hasCloseSecondTurn && (firstTurn.m_turnItem.m_turn == CarDirection::LeaveRoundAbout ||
                             IsGoStraightOrSlightTurn(firstTurn.m_turnItem.m_turn));
  RouteSegment::RoadNameInfo const & firstTurnStreetInfo =
      skipFirstTurnStreetName ? RouteSegment::RoadNameInfo{} : nextStreetInfo;

  std::string firstNotification =
      GenerateFirstTurnSound(firstTurn.m_turnItem, firstTurn.m_distMeters, firstTurnStreetInfo);
  if (m_nextTurnNotificationProgress == PronouncedNotification::Nothing)
    return;
  if (firstNotification.empty())
    return;
  turnNotifications.emplace_back(std::move(firstNotification));

  // PiMaps: at an exit, the real maneuver less than 1 km after it ("then in 600 m turn left"). Its own notice and
  // its phrase at the turn still come.
  if (m_piMapsVoice && m_nextTurnNotificationProgress == PronouncedNotification::Second)
  {
    std::string afterExit = GenerateAfterExitSound(turns);
    if (!afterExit.empty())
    {
      turnNotifications.back() += " " + afterExit;
      ApplyPhraseGap(firstTurn, turnNotifications);
      return;
    }
  }

  // Generating notifications like "Then turn left" if necessary.
  std::string secondNotification =
      GenerateFollowingTurnSound(turns, 1 /* followingIdx */, RouteSegment::RoadNameInfo{}, true /* useThenPrefix */);
  if (secondNotification.empty())
  {
    if (m_piMapsVoice)
      ApplyPhraseGap(firstTurn, turnNotifications);
    return;
  }

  // Concatenate to avoid a TTS pause between the two instructions.
  turnNotifications.back() += " " + secondNotification;

  // Turn notification with word "Then" (about the second turn) will be pronounced.
  // When this second turn become the first one the first notification about the turn
  // shall be skipped.
  // PiMaps: not after a filler phrase, which may itself be skipped: the real maneuver keeps its notice.
  if (!m_piMapsVoice || IsRealManeuver(firstTurn.m_turnItem))
    m_turnNotificationWithThen = true;
  if (m_piMapsVoice)
    ApplyPhraseGap(firstTurn, turnNotifications);
}

size_t NotificationManager::DropFillersBeforeDueManeuver(std::vector<TurnItemDist> & turns) const
{
  if (turns.empty() || IsRealManeuver(turns.front().m_turnItem))
    return 0;
  size_t real = 0;
  while (real < turns.size() && !IsRealManeuver(turns[real].m_turnItem))
  {
    // A real fork ahead is said; it is not dropped for a maneuver further on.
    if (turns[real].m_turnItem.m_competingWay)
      return 0;
    ++real;
  }
  if (real == turns.size())
    return 0;
  auto const & due = turns[real];
  double const firstNoticeM =
      GetVoiceNoticesM(GetVoiceRoadType(due.m_turnItem.m_fromMainRoad, m_speedMetersPerSecond), due.m_turnItem.m_turn)
          .front();
  double const atTurnM = m_settings.ComputeDistToPronounceDistM(m_speedMetersPerSecond, false /* pedestrian */);
  if (due.m_distMeters > std::max(firstNoticeM + m_speedMetersPerSecond * kVoiceLeadSeconds, double(atTurnM)))
    return 0;
  turns.erase(turns.begin(), turns.begin() + real);
  return real;
}

std::string NotificationManager::GenerateAfterExitSound(std::vector<TurnItemDist> const & turns) const
{
  auto const & exit = turns.front();
  if (exit.m_turnItem.m_turn != CarDirection::ExitHighwayToRight &&
      exit.m_turnItem.m_turn != CarDirection::ExitHighwayToLeft)
    return {};
  for (size_t i = 1; i < turns.size(); ++i)
  {
    double const gapM = turns[i].m_distMeters - exit.m_distMeters;
    if (gapM > kAfterExitMaxGapM)
      return {};
    if (!IsRealManeuver(turns[i].m_turnItem))
      continue;
    // A roundabout is said by its exit, like the "then" after other turns.
    if (turns[i].m_turnItem.m_turn == CarDirection::EnterRoundAbout && i + 1 < turns.size() &&
        IsClassicEntranceToRoundabout(turns[i], turns[i + 1]))
      return {};
    uint32_t units = 0;
    if (gapM >= kDistanceNotifyThresholdM)
      units = m_settings.RoundByPresetSoundedDistancesUnits(
          static_cast<uint32_t>(m_settings.ConvertMetersToUnits(gapM)));
    return GenerateTurnText(units, turns[i].m_turnItem.m_exitNum, true /* useThenInsteadOfDistance */,
                            turns[i].m_turnItem, RouteSegment::RoadNameInfo{});
  }
  return {};
}

void NotificationManager::ApplyPhraseGap(TurnItemDist const & turn, std::vector<std::string> & turnNotifications)
{
  if (turnNotifications.empty())
    return;
  double const now = NowSec();
  bool const priority = IsRealManeuver(turn.m_turnItem) || turn.m_turnItem.m_competingWay;
  if (!priority && m_lastPhraseAtSec >= 0.0 && now - m_lastPhraseAtSec < kPhraseMinGapSec)
  {
    LOG(LDEBUG, ("Voice: skipped,", std::lround(now - m_lastPhraseAtSec), "s after the last phrase |",
                 DebugPrint(turn.m_turnItem.m_turn), "idx", turn.m_turnItem.m_index));
    turnNotifications.clear();
    return;
  }
  m_lastPhraseAtSec = now;
}

std::string NotificationManager::GenerateFirstTurnSound(TurnItem const & turn, double distanceToTurnMeters,
                                                        RouteSegment::RoadNameInfo const & nextStreetInfo)
{
  if (m_nextTurnIndex != turn.m_index)
  {
    m_nextTurnNotificationProgress = PronouncedNotification::Nothing;
    m_nextTurnIndex = turn.m_index;
    m_noticesSaid = 0;
  }

  bool const pedestrian = turn.m_pedestrianTurn != PedestrianDirection::None;
  if (m_piMapsVoice && !pedestrian)
    return GenerateScheduledTurnSound(turn, distanceToTurnMeters, nextStreetInfo);

  uint32_t const distanceToPronounceNotificationM =
      m_settings.ComputeDistToPronounceDistM(m_speedMetersPerSecond, pedestrian);

  if (m_nextTurnNotificationProgress == PronouncedNotification::Nothing)
  {
    if (!m_settings.TooCloseForFisrtNotification(distanceToTurnMeters))
    {
      uint32_t const startPronounceDistMeters =
          m_settings.ComputeTurnDistanceM(m_speedMetersPerSecond) + distanceToPronounceNotificationM;
      if (distanceToTurnMeters < startPronounceDistMeters)
      {
        if (m_turnNotificationWithThen)
        {
          FastForwardFirstTurnNotification();
        }
        else
        {
          double const distToPronounceMeters = distanceToTurnMeters - distanceToPronounceNotificationM;
          if (distToPronounceMeters < 0)
          {
            FastForwardFirstTurnNotification();
            return {};  // The current position is too close to the turn for the first notification.
          }

          // Pronouncing first turn sound notification.
          double const distToPronounceUnits = m_settings.ConvertMetersToUnits(distToPronounceMeters);
          uint32_t const roundedDistToPronounceUnits =
              m_settings.RoundByPresetSoundedDistancesUnits(distToPronounceUnits);
          m_nextTurnNotificationProgress = PronouncedNotification::First;

          LOG(LINFO,
              ("TTS meters to pronounce", distanceToPronounceNotificationM, "meters to turn", distanceToTurnMeters,
               "meters to start pronounce", startPronounceDistMeters, "speed m/s", m_speedMetersPerSecond));
          return GenerateTurnText(roundedDistToPronounceUnits, turn.m_exitNum, false /* useThenInsteadOfDistance */,
                                  turn, nextStreetInfo);
        }
      }
    }
    else
    {
      // The first notification has not been pronounced but the distance to the turn is too short.
      // It happens if one turn follows shortly behind another one.
      m_nextTurnNotificationProgress = PronouncedNotification::First;
      FastForwardFirstTurnNotification();
    }
    return {};
  }

  if (m_nextTurnNotificationProgress == PronouncedNotification::First &&
      distanceToTurnMeters < distanceToPronounceNotificationM)
  {
    m_nextTurnNotificationProgress = PronouncedNotification::Second;
    FastForwardFirstTurnNotification();

    LOG(LINFO, ("TTS meters to pronounce", distanceToPronounceNotificationM, "meters to turn", distanceToTurnMeters,
                "speed m/s", m_speedMetersPerSecond));
    return GenerateTurnText(0 /* distMeters */, turn.m_exitNum, false /* useThenInsteadOfDistance */, turn,
                            nextStreetInfo);
  }
  return {};
}

std::string NotificationManager::GenerateScheduledTurnSound(TurnItem const & turn, double distanceToTurnMeters,
                                                            RouteSegment::RoadNameInfo const & nextStreetInfo)
{
  // GenerateFirstTurnSound has already moved m_nextTurnIndex to this turn; a new turn starts with no notices.
  if (m_nextTurnNotificationProgress == PronouncedNotification::Nothing && m_noticesSaid == 0)
    m_turnRoadType = GetVoiceRoadType(turn.m_fromMainRoad, m_speedMetersPerSecond);
  if (m_nextTurnNotificationProgress == PronouncedNotification::Second)
    return {};

  uint32_t const atTurnM = m_settings.ComputeDistToPronounceDistM(m_speedMetersPerSecond, false /* pedestrian */);
  if (distanceToTurnMeters < atTurnM)
  {
    // The phrase at the turn.
    m_nextTurnNotificationProgress = PronouncedNotification::Second;
    FastForwardFirstTurnNotification();
    return GenerateTurnText(0 /* distanceUnits */, turn.m_exitNum, false /* useThenInsteadOfDistance */, turn,
                            nextStreetInfo);
  }

  auto const & notices = GetVoiceNoticesM(m_turnRoadType, turn.m_turn);
  // PiMaps (dev-44): a slight turn between ramps gets only the phrase at the turn.
  if (turn.m_betweenRamps && !turn.m_competingWay && IsGoStraightOrSlightTurn(turn.m_turn))
  {
    m_noticesSaid = notices.size();
    if (m_nextTurnNotificationProgress == PronouncedNotification::Nothing)
      m_nextTurnNotificationProgress = PronouncedNotification::First;
    return {};
  }
  if (m_turnNotificationWithThen)
  {
    // Already said with "then" after the turn before: only the phrase at the turn is left.
    FastForwardFirstTurnNotification();
    m_noticesSaid = notices.size();
    return {};
  }

  // The nearest notice already reached (a route starting 300 m before a motorway exit gets only the 500 m one).
  double const leadM = m_speedMetersPerSecond * kVoiceLeadSeconds;
  size_t reached = notices.size();
  for (size_t i = m_noticesSaid; i < notices.size(); ++i)
  {
    if (distanceToTurnMeters <= notices[i] + leadM)
      reached = i;
  }
  if (reached == notices.size())
    return {};
  m_noticesSaid = reached + 1;
  if (m_nextTurnNotificationProgress == PronouncedNotification::Nothing)
    m_nextTurnNotificationProgress = PronouncedNotification::First;
  // Right before the phrase at the turn a notice would only repeat it. dev-44: with "atTurnM + 2 leads + 50 m" a city
  // notice (200 m) could never be said at 49 km/h; one lead and 30 m leaves it room.
  if (distanceToTurnMeters < atTurnM + leadM + 30.0)
    return {};

  // Not right after another notice of the same maneuver: the next one only 20 s and 300 m later.
  double const now = NowSec();
  if (m_lastNoticeAtSec >= 0.0 && m_lastNoticeIndex == turn.m_index &&
      (now - m_lastNoticeAtSec < kNoticeMinGapSec || m_lastNoticeDistM - distanceToTurnMeters < kNoticeMinGapM))
  {
    LOG(LDEBUG, ("Voice: notice skipped for", DebugPrint(turn.m_turn), "idx", turn.m_index, ",",
                 std::lround(now - m_lastNoticeAtSec), "s and", std::lround(m_lastNoticeDistM - distanceToTurnMeters),
                 "m after the last one"));
    return {};
  }
  m_lastNoticeIndex = turn.m_index;
  m_lastNoticeAtSec = now;
  m_lastNoticeDistM = distanceToTurnMeters;

  double sayM = std::max(0.0, distanceToTurnMeters - leadM);
  if (m_settings.GetLengthUnits() == measurement_utils::Units::Imperial)
    sayM = std::min(sayM, 1500.0);  // the longest sounded distance in feet is 5000
  uint32_t const units = m_settings.RoundByPresetSoundedDistancesUnits(
      static_cast<uint32_t>(m_settings.ConvertMetersToUnits(sayM)));
  return GenerateTurnText(units, turn.m_exitNum, false /* useThenInsteadOfDistance */, turn, nextStreetInfo);
}

double NotificationManager::NowSec() const
{
  if (m_nowForTestingSec >= 0.0)
    return m_nowForTestingSec;
  return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count();
}

void NotificationManager::Enable(bool enable)
{
  if (enable && !m_enabled)
    Reset();
  m_enabled = enable;
}

void NotificationManager::SetLengthUnits(measurement_utils::Units units)
{
  m_settings.SetLengthUnits(units);
  switch (units)
  {
  case measurement_utils::Units::Metric:
    m_settings.SetState(30 /* notificationTimeSeconds */, 200 /* minNotificationDistanceUnits */,
                        2000 /* maxNotificationDistanceUnits */, GetSoundedDistMeters() /* soundedDistancesUnits */,
                        measurement_utils::Units::Metric /* lengthUnits */);
    return;
  case measurement_utils::Units::Imperial:
    m_settings.SetState(30 /* notificationTimeSeconds */, 500 /* minNotificationDistanceUnits */,
                        5000 /* maxNotificationDistanceUnits */, GetSoundedDistFeet() /* soundedDistancesUnits */,
                        measurement_utils::Units::Imperial /* lengthUnits */);
    return;
  }
}

void NotificationManager::SetSpeedMetersPerSecond(double speed)
{
  // When the quality of GPS data is bad the current speed may be less then zero.
  // It's easy to reproduce at an office with Nexus 5.
  // In that case zero meters per second is used.
  m_speedMetersPerSecond = std::max(0., speed);
}

void NotificationManager::Reset()
{
  m_lastSilentLoggedIndex = 0;
  m_noticesSaid = 0;
  m_lastNoticeAtSec = -1.0;
  m_lastPhraseAtSec = -1.0;
  m_nextTurnNotificationProgress = PronouncedNotification::Nothing;
  m_nextTurnIndex = 0;
  m_turnNotificationWithThen = false;
  m_secondTurnNotification = CarDirection::None;
  m_secondTurnNotificationIndex = 0;
}

uint32_t NotificationManager::GetFirstNotificationDistM() const
{
  if (!m_settings.IsValid())
    return 0;
  return m_settings.ComputeTurnDistanceM(m_speedMetersPerSecond) + GetSecondNotificationDistM();
}

uint32_t NotificationManager::GetSecondNotificationDistM() const
{
  if (!m_settings.IsValid())
    return 0;
  return m_settings.ComputeDistToPronounceDistM(m_speedMetersPerSecond, false /* pedestrian */);
}

void NotificationManager::FastForwardFirstTurnNotification()
{
  m_turnNotificationWithThen = false;
  if (m_nextTurnNotificationProgress == PronouncedNotification::Nothing)
    m_nextTurnNotificationProgress = PronouncedNotification::First;
}

CarDirection NotificationManager::GenerateSecondTurnNotification(std::vector<TurnItemDist> const & turns)
{
  if (turns.size() < 2)
  {
    m_secondTurnNotificationIndex = 0;
    return CarDirection::None;
  }

  TurnItemDist const & firstTurn = turns[0];
  TurnItemDist const & secondTurn = turns[1];

  if (firstTurn.m_turnItem.m_index != m_secondTurnNotificationIndex)
    m_secondTurnNotificationIndex = 0;  // It's a new closest (first) turn.
  else if (m_secondTurnNotificationIndex != 0)
    return secondTurn.m_turnItem.m_turn;  // m_secondTurnNotificationIndex was set to true before.

  double const distBetweenTurnsMeters = secondTurn.m_distMeters - firstTurn.m_distMeters;
  ASSERT_LESS_OR_EQUAL(0., distBetweenTurnsMeters, ());

  if (distBetweenTurnsMeters > kSecondTurnThresholdDistM)
    return CarDirection::None;

  uint32_t const startPronounceDistMeters = m_settings.ComputeTurnDistanceM(m_speedMetersPerSecond) +
                                            m_settings.ComputeDistToPronounceDistM(m_speedMetersPerSecond);

  if (firstTurn.m_distMeters <= startPronounceDistMeters)
  {
    m_secondTurnNotificationIndex = firstTurn.m_turnItem.m_index;
    return secondTurn.m_turnItem.m_turn;  // It's time to inform about the turn after the next one.
  }

  return CarDirection::None;
}

void NotificationManager::SetLocaleWithJsonForTesting(std::string const & json, std::string const & locale)
{
  m_getTtsText.ForTestingSetLocaleWithJson(json, locale);
}

std::string DebugPrint(PronouncedNotification notificationProgress)
{
  switch (notificationProgress)
  {
  case PronouncedNotification::Nothing: return "Nothing";
  case PronouncedNotification::First: return "First";
  case PronouncedNotification::Second: return "Second";
  }

  ASSERT(false, ());
  std::stringstream out;
  out << "unknown PronouncedNotification (" << static_cast<int>(notificationProgress) << ")";
  return out.str();
}
}  // namespace sound
}  // namespace turns
}  // namespace routing
