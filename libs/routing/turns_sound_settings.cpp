#include "routing/turns_sound_settings.hpp"

#include "platform/measurement_utils.hpp"

#include "base/math.hpp"

#include <algorithm>
#include <cmath>

namespace routing
{
namespace turns
{
namespace sound
{
bool IsCompetingWay(ftypes::HighwayClass routeClass, double routeAngleDeg, ftypes::HighwayClass wayClass,
                    bool wayIsLink, double wayAngleDeg)
{
  using ftypes::HighwayClass;
  if (wayIsLink || wayClass == HighwayClass::Undefined)
    return false;
  // Lower values are more important roads.
  if (routeClass != HighwayClass::Undefined && wayClass > routeClass)
    return false;
  double diff = std::fabs(routeAngleDeg - wayAngleDeg);
  if (diff > 180.0)
    diff = 360.0 - diff;
  return diff < kCompetingWayMaxAngleDeg;
}

bool IsRampLike(VoiceRoad const & road)
{
  return road.m_isLink || (road.m_name.empty() && road.m_ref.empty());
}

bool IsJunctionStraightSilent(CarDirection dir, VoiceRoad const & out, bool competingWay)
{
  return dir == CarDirection::GoStraight && !competingWay && IsRampLike(out);
}

bool IsMainRoadEntrance(ftypes::HighwayClass fromClass, std::vector<VoiceRoad> const & after)
{
  using ftypes::HighwayClass;
  if (fromClass == HighwayClass::Motorway || fromClass == HighwayClass::Trunk)
    return false;
  for (auto const & road : after)
  {
    if (road.m_isLink)
      continue;
    return road.m_class == HighwayClass::Motorway || road.m_class == HighwayClass::Trunk;
  }
  return false;
}

bool IsRealManeuver(TurnItem const & turn)
{
  switch (turn.m_turn)
  {
  case CarDirection::TurnRight:
  case CarDirection::TurnLeft:
  case CarDirection::TurnSharpRight:
  case CarDirection::TurnSharpLeft:
  case CarDirection::UTurnLeft:
  case CarDirection::UTurnRight:
  case CarDirection::EnterRoundAbout:
  case CarDirection::LeaveRoundAbout:
  case CarDirection::ReachedYourDestination: return true;
  case CarDirection::ExitHighwayToRight:
  case CarDirection::ExitHighwayToLeft: return !turn.m_voiceKeepSide;
  default: return false;
  }
}

std::vector<size_t> KeepSidePhrasesToMute(std::vector<KeepSideTurn> const & turns)
{
  std::vector<size_t> mute;
  int lastSide = 0;
  double lastAtM = 0.0;
  for (size_t i = 0; i < turns.size(); ++i)
  {
    auto const & t = turns[i];
    if (t.m_silent || t.m_side == 0)
      continue;
    if (t.m_betweenRamps && t.m_side == lastSide && t.m_fromStartM - lastAtM < kKeepSideMinGapM)
    {
      mute.push_back(i);
      continue;
    }
    lastSide = t.m_side;
    lastAtM = t.m_fromStartM;
  }
  return mute;
}

VoiceSilence StraightVoiceSilence(VoiceRoad const & in, VoiceRoad const & out, bool otherWaysAllLinks,
                                  bool competingWay)
{
  using ftypes::HighwayClass;
  // A real fork: always said.
  if (competingWay)
    return VoiceSilence::None;
  // On or off a ramp: a real change of road.
  if (in.m_isLink != out.m_isLink)
    return VoiceSilence::None;
  // To a smaller road: said.
  bool const classKnown = in.m_class != HighwayClass::Undefined && out.m_class != HighwayClass::Undefined;
  if (classKnown && out.m_class > in.m_class)
    return VoiceSilence::None;

  bool const sameName = !in.m_name.empty() && in.m_name == out.m_name;
  bool const sameRef = !in.m_ref.empty() && in.m_ref == out.m_ref;
  bool const nameChanges = !in.m_name.empty() && !out.m_name.empty() && in.m_name != out.m_name;
  bool const refChanges = !in.m_ref.empty() && !out.m_ref.empty() && in.m_ref != out.m_ref;
  if ((sameName || sameRef) && !refChanges && !(nameChanges && !sameRef))
    return VoiceSilence::SameRoad;

  bool const mainRoad = in.m_class == HighwayClass::Motorway || in.m_class == HighwayClass::Trunk;
  if (mainRoad && !in.m_isLink && !out.m_isLink && out.m_class == in.m_class && otherWaysAllLinks && !refChanges)
    return VoiceSilence::MainCarriageway;
  return VoiceSilence::None;
}

VoiceRoadType GetVoiceRoadType(bool fromMainRoad, double speedMetersPerSecond)
{
  double const kmh = speedMetersPerSecond * 3.6;
  if (fromMainRoad || kmh >= kHighwaySpeedKmh)
    return VoiceRoadType::Highway;
  if (kmh >= kCitySpeedKmh)
    return VoiceRoadType::ExtraUrban;
  return VoiceRoadType::City;
}

std::vector<double> const & GetVoiceNoticesM(VoiceRoadType type, CarDirection dir)
{
  static std::vector<double> const highway = {kHighwayNoticeM, kHighwayReminderM};
  static std::vector<double> const highwayStraight = {kHighwayReminderM};
  if (type == VoiceRoadType::Highway && dir == CarDirection::GoStraight)
    return highwayStraight;
  static std::vector<double> const extraUrban = {kExtraUrbanNoticeM};
  static std::vector<double> const city = {kCityNoticeM};
  switch (type)
  {
  case VoiceRoadType::Highway: return highway;
  case VoiceRoadType::ExtraUrban: return extraUrban;
  case VoiceRoadType::City: return city;
  }
  return city;
}

std::string DebugPrint(VoiceRoadType type)
{
  switch (type)
  {
  case VoiceRoadType::Highway: return "highway";
  case VoiceRoadType::ExtraUrban: return "extra-urban";
  case VoiceRoadType::City: return "city";
  }
  return "unknown";
}

bool IsContinueForWorthSaying(double distanceToTurnM, double firstNoticeM, double speedMps)
{
  if (distanceToTurnM <= kContinueForMinDistM || distanceToTurnM < firstNoticeM + kContinueForNoticeGapM)
    return false;
  if (speedMps < 1.0)
    return true;
  double const toNoticeM = distanceToTurnM - firstNoticeM - speedMps * kVoiceLeadSeconds;
  return toNoticeM / speedMps >= kContinueForNoticeGapSec;
}

uint32_t RoundContinueForKm(double distanceM)
{
  double const km = distanceM / 1000.0;
  if (km < 2.5)
    return 2;
  if (km < 4.0)
    return 3;
  if (km < 7.5)
    return 5;
  if (km < 15.0)
    return 10;
  return static_cast<uint32_t>(std::min(100.0, std::round(km / 10.0) * 10.0));
}

bool IsRepeatedStraightPhrase(CarDirection lastDir, std::string const & lastRoadKey, double distSinceLastM,
                              CarDirection dir, std::string const & roadKey)
{
  return IsGoStraightOrSlightTurn(dir) && dir == lastDir && !roadKey.empty() && roadKey == lastRoadKey &&
         distSinceLastM < kSamePhraseMinDistM;
}

using namespace std;
using namespace measurement_utils;

void Settings::SetState(uint32_t notificationTimeSeconds, uint32_t minNotificationDistanceUnits,
                        uint32_t maxNotificationDistanceUnits, vector<uint32_t> const & soundedDistancesUnits,
                        measurement_utils::Units lengthUnits)
{
  m_timeSeconds = notificationTimeSeconds;
  m_minDistanceUnits = minNotificationDistanceUnits;
  m_maxDistanceUnits = maxNotificationDistanceUnits;
  m_soundedDistancesUnits = soundedDistancesUnits;
  m_lengthUnits = lengthUnits;
}

bool Settings::IsValid() const
{
  return m_minDistanceUnits <= m_maxDistanceUnits && !m_soundedDistancesUnits.empty() &&
         is_sorted(m_soundedDistancesUnits.cbegin(), m_soundedDistancesUnits.cend());
}

uint32_t Settings::ComputeTurnDistanceM(double speedMetersPerSecond) const
{
  ASSERT(IsValid(), ());

  double const turnNotificationDistanceM = m_timeSeconds * speedMetersPerSecond;
  return static_cast<uint32_t>(math::Clamp(turnNotificationDistanceM, ConvertUnitsToMeters(m_minDistanceUnits),
                                           ConvertUnitsToMeters(m_maxDistanceUnits)));
}

bool Settings::TooCloseForFisrtNotification(double distToTurnMeters) const
{
  return m_minDistToSayNotificationMeters >= distToTurnMeters;
}

uint32_t Settings::RoundByPresetSoundedDistancesUnits(uint32_t turnNotificationUnits) const
{
  ASSERT(IsValid(), ());

  auto it = upper_bound(m_soundedDistancesUnits.cbegin(), m_soundedDistancesUnits.cend(), turnNotificationUnits,
                        less_equal<uint32_t>());
  // Rounding up the result.
  if (it != m_soundedDistancesUnits.cend())
    return *it;

  ASSERT(false, ("m_soundedDistancesUnits shall contain bigger values."));
  return m_soundedDistancesUnits.empty() ? 0 : m_soundedDistancesUnits.back();
}

double Settings::ConvertMetersPerSecondToUnitsPerSecond(double speedInMetersPerSecond) const
{
  switch (m_lengthUnits)
  {
  case Units::Metric: return speedInMetersPerSecond;
  case Units::Imperial: return MetersToFeet(speedInMetersPerSecond);
  }

  ASSERT(false, ("m_lengthUnits is equal to unknown value."));
  return 0.;
}

double Settings::ConvertUnitsToMeters(double distanceInUnits) const
{
  switch (m_lengthUnits)
  {
  case Units::Metric: return distanceInUnits;
  case Units::Imperial: return FeetToMeters(distanceInUnits);
  }

  ASSERT(false, ());
  return 0.;
}

double Settings::ConvertMetersToUnits(double distanceInMeters) const
{
  switch (m_lengthUnits)
  {
  case Units::Metric: return distanceInMeters;
  case Units::Imperial: return MetersToFeet(distanceInMeters);
  }

  ASSERT(false, ());
  return 0.;
}

uint32_t Settings::ComputeDistToPronounceDistM(double speedMetersPerSecond, bool pedestrian) const
{
  ASSERT_LESS_OR_EQUAL(0, speedMetersPerSecond, ());

  auto const startBeforeSeconds = pedestrian ? m_startBeforeSecondsPedestrian : m_startBeforeSecondsVehicle;
  auto const minStartBeforeMeters = pedestrian ? m_minStartBeforeMetersPedestrian : m_minStartBeforeMetersVehicle;
  auto const maxStartBeforeMeters = pedestrian ? m_maxStartBeforeMetersPedestrian : m_maxStartBeforeMetersVehicle;

  uint32_t const startBeforeMeters = static_cast<uint32_t>(speedMetersPerSecond * startBeforeSeconds);

  return math::Clamp(startBeforeMeters, minStartBeforeMeters, maxStartBeforeMeters);
}

string DebugPrint(Notification const & notification)
{
  stringstream out;
  out << "Notification [ m_distanceUnits == " << notification.m_distanceUnits
      << ", m_exitNum == " << notification.m_exitNum
      << ", m_useThenInsteadOfDistance == " << notification.m_useThenInsteadOfDistance
      << ", m_turnDir == " << DebugPrint(notification.m_turnDir)
      << ", m_turnDirPedestrian == " << DebugPrint(notification.m_turnDirPedestrian)
      << ", m_lengthUnits == " << DebugPrint(notification.m_lengthUnits) << " ]" << endl;
  return out.str();
}

VecPairDist const & GetAllSoundedDistUntilMeters()
{
  // The vector below has to be sorted. It is checked in unit test GetAllSoundedDistMetersTest
  static VecPairDist const inst = {{50, "in_50_meters"},        {100, "in_100_meters"},      {200, "in_200_meters"},
                                   {250, "in_250_meters"},      {300, "in_300_meters"},      {400, "in_400_meters"},
                                   {500, "in_500_meters"},      {600, "in_600_meters"},      {700, "in_700_meters"},
                                   {750, "in_750_meters"},      {800, "in_800_meters"},      {900, "in_900_meters"},
                                   {1000, "in_1_kilometer"},    {1500, "in_1_5_kilometers"}, {2000, "in_2_kilometers"},
                                   {2500, "in_2_5_kilometers"}, {3000, "in_3_kilometers"}};
  return inst;
}

VecPairDist const & GetAllSoundedDistUntilFeet()
{
  // The vector below has to be sorted. It is checked in unit test GetAllSoundedDistFeet
  static VecPairDist const inst = {
      {50, "in_50_feet"},     {100, "in_100_feet"},   {200, "in_200_feet"},   {300, "in_300_feet"},
      {400, "in_400_feet"},   {500, "in_500_feet"},   {600, "in_600_feet"},   {700, "in_700_feet"},
      {800, "in_800_feet"},   {900, "in_900_feet"},   {1000, "in_1000_feet"}, {1500, "in_1500_feet"},
      {2000, "in_2000_feet"}, {2500, "in_2500_feet"}, {3000, "in_3000_feet"}, {3500, "in_3500_feet"},
      {4000, "in_4000_feet"}, {4500, "in_4500_feet"}, {5000, "in_5000_feet"}, {5280, "in_1_mile"},
      {7920, "in_1_5_miles"}, {10560, "in_2_miles"}};
  return inst;
}

VecPairDist const & GetAllSoundedDistFromMeters()
{
  // The vector below has to be sorted. It is checked in unit test GetAllSoundedDistMetersTest
  static VecPairDist const inst = {
      {50, "from_50_meters"},        {100, "from_100_meters"},      {200, "from_200_meters"},
      {250, "from_250_meters"},      {300, "from_300_meters"},      {400, "from_400_meters"},
      {500, "from_500_meters"},      {600, "from_600_meters"},      {700, "from_700_meters"},
      {750, "from_750_meters"},      {800, "from_800_meters"},      {900, "from_900_meters"},
      {1000, "from_1_kilometer"},    {1500, "from_1_5_kilometers"}, {2000, "from_2_kilometers"},
      {2500, "from_2_5_kilometers"}, {3000, "from_3_kilometers"}};
  return inst;
}

VecPairDist const & GetAllSoundedDistFromFeet()
{
  // The vector below has to be sorted. It is checked in unit test GetAllSoundedDistFeet
  static VecPairDist const inst = {
      {50, "from_50_feet"},     {100, "from_100_feet"},   {200, "from_200_feet"},   {300, "from_300_feet"},
      {400, "from_400_feet"},   {500, "from_500_feet"},   {600, "from_600_feet"},   {700, "from_700_feet"},
      {800, "from_800_feet"},   {900, "from_900_feet"},   {1000, "from_1000_feet"}, {1500, "from_1500_feet"},
      {2000, "from_2000_feet"}, {2500, "from_2500_feet"}, {3000, "from_3000_feet"}, {3500, "from_3500_feet"},
      {4000, "from_4000_feet"}, {4500, "from_4500_feet"}, {5000, "from_5000_feet"}, {5280, "from_1_mile"},
      {7920, "from_1_5_miles"}, {10560, "from_2_miles"}};
  return inst;
}

vector<uint32_t> const & GetSoundedDistMeters()
{
  // The vector has to be sorted. Besides that any of its elements has to be contained in
  // the vector which GetAllSoundedDistUntilMeters() and GetAllSoundedDistFromMeters() returns.
  // It is checked in the unit test GetSoundedDistMeters.
  static vector<uint32_t> const inst = {200, 300, 400, 500, 600, 700, 800, 900, 1000, 1500, 2000};
  return inst;
}

vector<uint32_t> const & GetSoundedDistFeet()
{
  // The vector has to be sorted. Besides that any of its elements has to be contained in
  // the vector which GetAllSoundedDistUntilMeters() and GetAllSoundedDistFromMeters() returns.
  // It is checked in the unit test GetSoundedDistFeet.
  static vector<uint32_t> const inst = {500, 600, 700, 800, 900, 1000, 1500, 2000, 3000, 4000, 5000};
  return inst;
}
}  // namespace sound
}  // namespace turns
}  // namespace routing
