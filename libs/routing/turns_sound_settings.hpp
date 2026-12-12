#pragma once

#include "routing/route.hpp"
#include "routing/turns.hpp"

#include "indexer/ftypes_matcher.hpp"

#include "platform/measurement_utils.hpp"

#include "base/assert.hpp"

#include <cstdint>
#include <utility>
#include <vector>

namespace routing
{
namespace turns
{
namespace sound
{
/// PiMaps: a road at a junction, for what the voice says about straight and slight turns.
struct VoiceRoad
{
  std::string m_name;
  std::string m_ref;
  ftypes::HighwayClass m_class = ftypes::HighwayClass::Undefined;
  bool m_isLink = false;
};

/// PiMaps: whether GoStraight / TurnSlightRight / TurnSlightLeft from |in| to |out| is said. Muted on the same road
/// (same name or ref, the class does not drop) and on the main carriageway of a motorway or trunk when the other
/// ways are only ramps (|otherWaysAllLinks|). Said when it is a real choice: the name or ref changes, the class
/// drops, or the route leaves the road for another one.
/// |competingWay|: another way at the junction competes with the route (see IsCompetingWay): then it is a real fork
/// and the phrase is always said.
VoiceSilence StraightVoiceSilence(VoiceRoad const & in, VoiceRoad const & out, bool otherWaysAllLinks,
                                  bool competingWay = false);

/// PiMaps (dev-44, 12.12: 11 phrases in 53 s on the ramps of a motorway exit): going straight onto a ramp or onto a
/// road with neither name nor ref is not said, unless another road competes at the junction.
bool IsJunctionStraightSilent(CarDirection dir, VoiceRoad const & out, bool competingWay);
/// PiMaps: a ramp, or a road with neither name nor ref (as the ramps of a junction often are).
bool IsRampLike(VoiceRoad const & road);

/// PiMaps (dev-44: "Prendi l'uscita" onto the motorway): whether an exit from a road of class |fromClass| is an
/// entrance: the first road after the ramps in |after| (the roads after the maneuver, in order) is a motorway, or a
/// trunk when |fromClass| is smaller. From a motorway or trunk it is always an exit.
bool IsMainRoadEntrance(ftypes::HighwayClass fromClass, std::vector<VoiceRoad> const & after);

/// PiMaps: a maneuver that is never muted or skipped and may follow "then": turns, sharp turns, U-turns,
/// roundabouts, exits (not said as "keep right/left") and the destination. Straight and slight turns are fillers.
bool IsRealManeuver(TurnItem const & turn);

/// PiMaps: a slight turn between ramps is not said when a "keep" phrase of the same side came less than this before.
double constexpr kKeepSideMinGapM = 300.0;
/// PiMaps: a turn on the route for KeepSidePhrasesToMute: |m_side| +1 "keep right", -1 "keep left", 0 other.
struct KeepSideTurn
{
  int m_side = 0;
  bool m_betweenRamps = false;
  bool m_silent = false;
  double m_fromStartM = 0.0;
};
/// PiMaps: the indices of the slight turns between ramps whose "keep" phrase repeats the same side said less than
/// kKeepSideMinGapM before (only phrases that are said count).
std::vector<size_t> KeepSidePhrasesToMute(std::vector<KeepSideTurn> const & turns);

/// PiMaps: at least this long between two phrases; a filler phrase (straight, slight, "continue for") that would come
/// sooner is skipped. Real maneuvers (IsRealManeuver) are never skipped.
double constexpr kPhraseMinGapSec = 8.0;
/// PiMaps: after an exit, the next real maneuver closer than this is said with the exit ("then in 600 m turn left").
double constexpr kAfterExitMaxGapM = 1000.0;

/// PiMaps: a way at a junction (not the route's) that makes it a real fork: not a ramp, of the class of the road the
/// route takes or more important, less than kCompetingWayMaxAngleDeg from the route's direction. dev-42: the A1
/// splitting, the route keeping right on the A1 and the A3 to the left a few degrees away was not said.
double constexpr kCompetingWayMaxAngleDeg = 45.0;
bool IsCompetingWay(ftypes::HighwayClass routeClass, double routeAngleDeg, ftypes::HighwayClass wayClass,
                    bool wayIsLink, double wayAngleDeg);

/// PiMaps: when the voice speaks, like Google Maps: by road type, not only by seconds.
enum class VoiceRoadType
{
  Highway,     /**< motorway/trunk, or at least kHighwaySpeedKmh: notice at ~2 km, reminder at ~500 m, at the turn */
  ExtraUrban,  /**< kCitySpeedKmh to kHighwaySpeedKmh: notice at ~500 m, at the turn */
  City,        /**< below kCitySpeedKmh: notice at ~200 m, at the turn */
};
double constexpr kHighwaySpeedKmh = 80.0;
double constexpr kCitySpeedKmh = 50.0;
double constexpr kHighwayNoticeM = 2000.0;
double constexpr kHighwayReminderM = 500.0;
double constexpr kExtraUrbanNoticeM = 500.0;
double constexpr kCityNoticeM = 200.0;
/// At most this many phrases per maneuver (the notices plus the one at the turn).
uint32_t constexpr kHighwayMaxPhrases = 3;
uint32_t constexpr kOtherMaxPhrases = 2;
/// Two maneuvers closer than this are said in one phrase with "then".
double constexpr kThenMaxGapM = 150.0;
/// Two notices with a distance of the same maneuver: at least this long and this far apart, or the later one is
/// skipped (dev-43: "in 700 m" after a re-plan, then "in 500 m" 7 s later). The phrase at the turn always comes.
double constexpr kNoticeMinGapSec = 20.0;
double constexpr kNoticeMinGapM = 300.0;
/// A notice starts this many seconds before its distance (the time to say it).
double constexpr kVoiceLeadSeconds = 3.0;

VoiceRoadType GetVoiceRoadType(bool fromMainRoad, double speedMetersPerSecond);
/// The advance notices of a road type, farthest first (the phrase at the turn comes on top). Going straight has no
/// 2 km notice on a motorway (dev-43: "go straight" said 3 times at a motorway fork): only ~500 m and at the turn.
std::vector<double> const & GetVoiceNoticesM(VoiceRoadType type, CarDirection dir);
std::string DebugPrint(VoiceRoadType type);

/// PiMaps: after a maneuver said, "Continue for X km" if the next one said is further than this.
double constexpr kContinueForMinDistM = 2000.0;
/// PiMaps: "Continue for X km" only if the next maneuver's first notice (|firstNoticeM| before it) is not close:
/// at least kContinueForNoticeGapM beyond it and kContinueForNoticeGapSec away at |speedMps| (dev-43: "Continue for
/// 3 km", then "In 2 km" 34 s later).
double constexpr kContinueForNoticeGapM = 1500.0;
double constexpr kContinueForNoticeGapSec = 60.0;
bool IsContinueForWorthSaying(double distanceToTurnM, double firstNoticeM, double speedMps);

/// PiMaps: the X of "Continue for X km": 2, 3, 5, 10, then by 10 km up to 100.
uint32_t RoundContinueForKm(double distanceM);

/// PiMaps: the same straight/slight phrase on the same road is not said again within this distance.
double constexpr kSamePhraseMinDistM = 2000.0;
/// PiMaps: whether a straight/slight turn repeats the last one said: same direction, same road (|roadKey|, ref or
/// name, not empty) and less than kSamePhraseMinDistM after it.
bool IsRepeatedStraightPhrase(CarDirection lastDir, std::string const & lastRoadKey, double distSinceLastM,
                              CarDirection dir, std::string const & roadKey);
/// \brief The Settings struct is a structure for gathering information about turn sound
/// notifications settings.
/// Part distance parameters shall be set in m_lengthUnits. (Meters of feet for the time being.)
/// Another part in meters. See the suffix to understand which units are used.
class Settings
{
  friend void UnitTest_TurnNotificationSettingsMetersTest();
  friend void UnitTest_TurnNotificationSettingsFeetTest();
  friend void UnitTest_TurnNotificationSettingsNotValidTest();

  uint32_t m_timeSeconds;
  uint32_t m_minDistanceUnits;
  uint32_t m_maxDistanceUnits;

  /// To inform an end user about the next turn with the help of an voice information message
  /// an operation system needs:
  /// - to launch TTS subsystem;
  /// - to pronounce the message.
  /// So to inform the user in time it's necessary to start
  /// m_startBeforeSeconds before the time. It is used in the following way:
  /// we start playing voice notice in m_startBeforeSeconds * TurnsSound::m_speedMetersPerSecond
  /// meters before the turn (for the second voice notification).
  /// When m_startBeforeSeconds * TurnsSound::m_speedMetersPerSecond is too small or too large
  /// we use m_{min|max}StartBeforeMeters to clamp the value.
  uint32_t m_startBeforeSecondsVehicle;
  uint32_t m_minStartBeforeMetersVehicle;
  uint32_t m_maxStartBeforeMetersVehicle;

  uint32_t m_startBeforeSecondsPedestrian = 0;
  uint32_t m_minStartBeforeMetersPedestrian = 0;
  uint32_t m_maxStartBeforeMetersPedestrian = 0;

  /// m_minDistToSayNotificationMeters is minimum distance between two turns
  /// when pronouncing the first notification about the second turn makes sense.
  uint32_t m_minDistToSayNotificationMeters;

  /// \brief m_distancesToPronounce is a list of distances in m_lengthUnits
  ///  which are ready to be pronounced.
  std::vector<uint32_t> m_soundedDistancesUnits;
  measurement_utils::Units m_lengthUnits;

public:
  // This constructor is for testing only.
  // TODO: Do not compile it for production. Either use a static method or derive it in tests.
  Settings(uint32_t notificationTimeSeconds, uint32_t minNotificationDistanceUnits,
           uint32_t maxNotificationDistanceUnits, uint32_t startBeforeSeconds, uint32_t minStartBeforeMeters,
           uint32_t maxStartBeforeMeters, uint32_t minDistToSayNotificationMeters,
           std::vector<uint32_t> const & soundedDistancesUnits, measurement_utils::Units lengthUnits)
    : m_timeSeconds(notificationTimeSeconds)
    , m_minDistanceUnits(minNotificationDistanceUnits)
    , m_maxDistanceUnits(maxNotificationDistanceUnits)
    , m_startBeforeSecondsVehicle(startBeforeSeconds)
    , m_minStartBeforeMetersVehicle(minStartBeforeMeters)
    , m_maxStartBeforeMetersVehicle(maxStartBeforeMeters)
    , m_minDistToSayNotificationMeters(minDistToSayNotificationMeters)
    , m_soundedDistancesUnits(soundedDistancesUnits)
    , m_lengthUnits(lengthUnits)
  {
    ASSERT(!m_soundedDistancesUnits.empty(), ());
  }

  Settings(uint32_t startBeforeSecondsVehicle, uint32_t minStartBeforeMetersVehicle,
           uint32_t maxStartBeforeMetersVehicle, uint32_t minDistToSayNotificationMeters,
           uint32_t startBeforeSecondsPedestrian, uint32_t minStartBeforeMetersPedestrian,
           uint32_t maxStartBeforeMetersPedestrian)
    : m_timeSeconds(0)
    , m_minDistanceUnits(0)
    , m_maxDistanceUnits(0)
    , m_startBeforeSecondsVehicle(startBeforeSecondsVehicle)
    , m_minStartBeforeMetersVehicle(minStartBeforeMetersVehicle)
    , m_maxStartBeforeMetersVehicle(maxStartBeforeMetersVehicle)
    , m_startBeforeSecondsPedestrian(startBeforeSecondsPedestrian)
    , m_minStartBeforeMetersPedestrian(minStartBeforeMetersPedestrian)
    , m_maxStartBeforeMetersPedestrian(maxStartBeforeMetersPedestrian)
    , m_minDistToSayNotificationMeters(minDistToSayNotificationMeters)
    , m_lengthUnits(measurement_utils::Units::Metric)
  {}

  void SetState(uint32_t notificationTimeSeconds, uint32_t minNotificationDistanceUnits,
                uint32_t maxNotificationDistanceUnits, std::vector<uint32_t> const & soundedDistancesUnits,
                measurement_utils::Units lengthUnits);

  /// \brief IsValid checks if Settings data is consistent.
  /// \warning The complexity is up to linear in size of m_soundedDistancesUnits.
  /// \note For any instance created by default constructor IsValid() returns false.
  bool IsValid() const;

  /// \brief computes the distance an end user shall be informed about the future turn.
  /// \param speedMetersPerSecond is a speed. For example it could be a current speed of an end
  /// user.
  /// \return distance in meters.
  uint32_t ComputeTurnDistanceM(double speedMetersPerSecond) const;

  /// \brief computes the distance which will be passed at the |speedMetersPerSecond|
  /// while pronouncing turn sound notification.
  uint32_t ComputeDistToPronounceDistM(double speedMetersPerSecond, bool pedestrian = false) const;

  /// @return true if distToTurnMeters is too short to start pronouncing first turn notification.
  bool TooCloseForFisrtNotification(double distToTurnMeters) const;

  /// \brief RoundByPresetSoundedDistancesUnits rounds off its parameter by
  /// m_soundedDistancesUnits.
  /// \param turnNotificationDistance is a distance in m_lengthUnits.
  /// \return the distance which will be used (will be pronounced) in the next turn sound
  /// notification in m_lengthUnits units. (Meters of feet for the time being.)
  /// The result will be one of the m_soundedDistancesUnits values.
  uint32_t RoundByPresetSoundedDistancesUnits(uint32_t turnNotificationUnits) const;

  inline measurement_utils::Units GetLengthUnits() const { return m_lengthUnits; }
  inline void SetLengthUnits(measurement_utils::Units units) { m_lengthUnits = units; }
  double ConvertMetersPerSecondToUnitsPerSecond(double speedInMetersPerSecond) const;
  double ConvertUnitsToMeters(double distanceInUnits) const;
  double ConvertMetersToUnits(double distanceInMeters) const;
  void ForTestingSetNotificationTimeSecond(uint32_t time) { m_timeSeconds = time; }
};

/// \brief The Notification struct contains all the information about the next sound
/// notification to pronounce.
struct Notification
{
  /// m_distanceUnits is a distance to the turn in m_lengthUnits (meters or feet).
  /// If m_distanceUnits == 0 then the information about distance to the turn shall
  /// not be pronounced.
  uint32_t m_distanceUnits;
  uint8_t m_exitNum;
  /// if m_useThenInsteadOfDistance == true the m_distanceUnits is ignored.
  /// The word "Then" will be pronounced instead of the distance.
  bool m_useThenInsteadOfDistance;
  /// if m_useAtEndOfRoadPrefix == true, "At the end of the road" replaces the distance
  /// for T-junction turn announcements.
  bool m_useAtEndOfRoadPrefix = false;
  /// if m_useAtRoundaboutPrefix == true, "At the roundabout," precedes the "take the Nth exit"
  /// instruction (advance notification) or the chained exit announcement.
  bool m_useAtRoundaboutPrefix = false;
  bool m_alwaysUseRoundaboutExitNumbers = false;
  bool m_removeLastDot = false;
  /// PiMaps: an exit said "take the ramp" (see TurnItem::m_voiceRamp).
  bool m_ramp = false;
  CarDirection m_turnDir = CarDirection::None;
  PedestrianDirection m_turnDirPedestrian = PedestrianDirection::None;
  measurement_utils::Units m_lengthUnits;
  RouteSegment::RoadNameInfo m_nextStreetInfo;

  Notification(uint32_t distanceUnits, uint8_t exitNum, bool useThenInsteadOfDistance,
               bool alwaysUseRoundaboutExitNumbers, bool removeLastDot, CarDirection turnDir,
               PedestrianDirection pedestrianDirection, measurement_utils::Units lengthUnits,
               RouteSegment::RoadNameInfo const & nextStreetInfo)
    : m_distanceUnits(distanceUnits)
    , m_exitNum(exitNum)
    , m_useThenInsteadOfDistance(useThenInsteadOfDistance)
    , m_alwaysUseRoundaboutExitNumbers(alwaysUseRoundaboutExitNumbers)
    , m_removeLastDot(removeLastDot)
    , m_turnDir(turnDir)
    , m_turnDirPedestrian(pedestrianDirection)
    , m_lengthUnits(lengthUnits)
    , m_nextStreetInfo(nextStreetInfo)
  {}

  Notification(uint32_t distanceUnits, uint8_t exitNum, bool useThenInsteadOfDistance, CarDirection turnDir,
               measurement_utils::Units lengthUnits, RouteSegment::RoadNameInfo const & nextStreetInfo,
               bool useAtRoundaboutPrefix = false)
    : m_distanceUnits(distanceUnits)
    , m_exitNum(exitNum)
    , m_useThenInsteadOfDistance(useThenInsteadOfDistance)
    , m_useAtRoundaboutPrefix(useAtRoundaboutPrefix)
    , m_turnDir(turnDir)
    , m_lengthUnits(lengthUnits)
    , m_nextStreetInfo(nextStreetInfo)
  {}

  Notification(uint32_t distanceUnits, uint8_t exitNum, bool useThenInsteadOfDistance, CarDirection turnDir,
               measurement_utils::Units lengthUnits, bool useAtRoundaboutPrefix = false)
    : m_distanceUnits(distanceUnits)
    , m_exitNum(exitNum)
    , m_useThenInsteadOfDistance(useThenInsteadOfDistance)
    , m_useAtRoundaboutPrefix(useAtRoundaboutPrefix)
    , m_turnDir(turnDir)
    , m_lengthUnits(lengthUnits)
  {}

  bool operator==(Notification const & rhv) const
  {
    return m_distanceUnits == rhv.m_distanceUnits && m_exitNum == rhv.m_exitNum &&
           m_useThenInsteadOfDistance == rhv.m_useThenInsteadOfDistance &&
           m_useAtEndOfRoadPrefix == rhv.m_useAtEndOfRoadPrefix &&
           m_useAtRoundaboutPrefix == rhv.m_useAtRoundaboutPrefix && m_turnDir == rhv.m_turnDir &&
           m_alwaysUseRoundaboutExitNumbers == rhv.m_alwaysUseRoundaboutExitNumbers &&
           m_removeLastDot == rhv.m_removeLastDot && m_turnDir == rhv.m_turnDir &&
           m_turnDirPedestrian == rhv.m_turnDirPedestrian && m_lengthUnits == rhv.m_lengthUnits &&
           m_nextStreetInfo == rhv.m_nextStreetInfo;
  }

  bool IsPedestrianNotification() const { return m_turnDirPedestrian != PedestrianDirection::None; }
};

std::string DebugPrint(Notification const & turnGeom);

using PairDist = std::pair<uint32_t, char const *>;
using VecPairDist = std::vector<PairDist>;

/// @return a reference to a vector of pairs of a distance in meters and a text id.
/// All the distances are translated in supported languages and can be pronounced.
/// The distances are grammatically correct for a distance travelling towards a place.
VecPairDist const & GetAllSoundedDistUntilMeters();
/// @return a reference to a vector of pairs of a distance in feet and a text id.
/// All the distances are translated in supported languages and can be pronounced.
/// The distances are grammatically correct for a distance travelling towards a place.
VecPairDist const & GetAllSoundedDistUntilFeet();
/// @return a reference to a vector of pairs of a distance in meters and a text id.
/// All the distances are translated in supported languages and can be pronounced.
/// The distances are grammatically correct for a distance travelling away from a place.
VecPairDist const & GetAllSoundedDistFromMeters();
/// @return a reference to a vector of pairs of a distance in feet and a text id.
/// All the distances are translated in supported languages and can be pronounced.
/// The distances are grammatically correct for a distance travelling away from a place.
VecPairDist const & GetAllSoundedDistFromFeet();

// @TODO(vbykoianko) Now GetSoundedDistMeters/Feet() functions returns a subset of
// the result of GetAllSoundedDistMeters/Feet() functions. So GetAllSoundedDistMeters/Feet()
// returns more distances.
// After the tuning of turn sound notification is finished to do
// * remove all unnecessary distances from GetAllSoundedDistMeters/Feet().
// * remove all unnecessary string form resources. It let us to reduce the size of apk/ipa by
// 10-20KB.
// * remove GetSoundedDistMeters/Feet() and use lambda in TurnsSound::SetLengthUnits
// to convert from vector<pair<uint32_t, char const *>> to vector<uint32_t>.

/// @return distance in meters which are used for turn sound generation.
std::vector<uint32_t> const & GetSoundedDistMeters();
/// @return distance in feet which are used for turn sound generation.
std::vector<uint32_t> const & GetSoundedDistFeet();

}  // namespace sound
}  // namespace turns
}  // namespace routing
