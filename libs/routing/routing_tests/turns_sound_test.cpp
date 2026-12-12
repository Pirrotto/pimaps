#include "testing/testing.hpp"

#include "routing/turns_notification_manager.hpp"
#include "routing/turns_sound_settings.hpp"

#include "platform/platform.hpp"

#include "base/string_utils.hpp"

#include <algorithm>
#include <filesystem>
#include <vector>

namespace turns_sound_test
{
using namespace std;
using routing::RouteSegment;
using routing::turns::CarDirection;
using routing::turns::TurnItemDist;
using routing::turns::sound::NotificationManager;
using routing::turns::sound::Settings;

// An error to compare two double after conversion feet to meters.
double const kEps = 1.;

UNIT_TEST(TurnNotificationSettings_MetersTest)
{
  Settings const settings(
      20 /* notificationTimeSeconds */, 200 /* minNotificationDistanceUnits */, 700 /* maxNotificationDistanceUnits */,
      5 /* m_startBeforeSeconds */, 25 /* m_minStartBeforeMeters */, 150 /* m_maxStartBeforeMeters */,
      170 /* m_minDistToSayNotificationMeters */, {100, 200, 300, 400, 500, 600, 700} /* soundedDistancesUnits */,
      measurement_utils::Units::Metric /* lengthUnits */);

  TEST(settings.IsValid(), ());
  TEST(AlmostEqualAbs(settings.ConvertMetersPerSecondToUnitsPerSecond(20.), 20., kEps), ());
  TEST(AlmostEqualAbs(settings.ConvertMetersPerSecondToUnitsPerSecond(0.), 0., kEps), ());
  TEST(AlmostEqualAbs(settings.ConvertUnitsToMeters(300. /* distanceInUnits */), 300., kEps), ());
  TEST_EQUAL(settings.RoundByPresetSoundedDistancesUnits(300 /* distanceInUnits */), 300, ());
  TEST_EQUAL(settings.RoundByPresetSoundedDistancesUnits(0 /* distanceInUnits */), 100, ());

  TEST_EQUAL(settings.ComputeTurnDistanceM(0. /* speedMetersPerSecond */), 200., ());
  TEST_EQUAL(settings.ComputeTurnDistanceM(10. /* speedMetersPerSecond */), 200., ());
  TEST_EQUAL(settings.ComputeTurnDistanceM(20. /* speedMetersPerSecond */), 400., ());
  TEST_EQUAL(settings.ComputeTurnDistanceM(35. /* speedMetersPerSecond */), 700., ());
  TEST_EQUAL(settings.ComputeTurnDistanceM(200. /* speedMetersPerSecond */), 700., ());

  TEST_EQUAL(settings.ComputeDistToPronounceDistM(0. /* speedMetersPerSecond */), 25., ());
  TEST_EQUAL(settings.ComputeDistToPronounceDistM(10. /* speedMetersPerSecond */), 50., ());
  TEST_EQUAL(settings.ComputeDistToPronounceDistM(20. /* speedMetersPerSecond */), 100., ());
  TEST_EQUAL(settings.ComputeDistToPronounceDistM(35. /* speedMetersPerSecond */), 150., ());
  TEST_EQUAL(settings.ComputeDistToPronounceDistM(200. /* speedMetersPerSecond */), 150., ());
}

UNIT_TEST(TurnNotificationSettings_FeetTest)
{
  Settings const settings(
      20 /* notificationTimeSeconds */, 500 /* minNotificationDistanceUnits */, 2000 /* maxNotificationDistanceUnits */,
      5 /* m_startBeforeSeconds */, 25 /* m_minStartBeforeMeters */, 150 /* m_maxStartBeforeMeters */,
      170 /* m_minDistToSayNotificationMeters */, {200, 400, 600, 800, 1000, 1500, 2000} /* soundedDistancesUnits */,
      measurement_utils::Units::Imperial /* lengthUnits */);

  TEST(settings.IsValid(), ());
  TEST(AlmostEqualAbs(settings.ConvertMetersPerSecondToUnitsPerSecond(20.), 65., kEps), ());
  TEST(AlmostEqualAbs(settings.ConvertMetersPerSecondToUnitsPerSecond(0.), 0., kEps), ());
  TEST(AlmostEqualAbs(settings.ConvertUnitsToMeters(300. /* distanceInUnits */), 91., kEps), ());
  TEST_EQUAL(settings.RoundByPresetSoundedDistancesUnits(500 /* distanceInUnits */), 600, ());
  TEST_EQUAL(settings.RoundByPresetSoundedDistancesUnits(0 /* distanceInUnits */), 200, ());
}

UNIT_TEST(TurnNotificationSettings_NotValidTest)
{
  Settings settings1(
      20 /* notificationTimeSeconds */, 500 /* minNotificationDistanceUnits */, 2000 /* maxNotificationDistanceUnits */,
      5 /* m_startBeforeSeconds */, 25 /* m_minStartBeforeMeters */, 150 /* m_maxStartBeforeMeters */,
      170 /* m_minDistToSayNotificationMeters */, {200, 400, 800, 600, 1000, 1500, 2000} /* soundedDistancesUnits */,
      measurement_utils::Units::Imperial /* lengthUnits */);
  TEST(!settings1.IsValid(), ());

  Settings settings2(20 /* notificationTimeSeconds */, 5000 /* minNotificationDistanceUnits */,
                     2000 /* maxNotificationDistanceUnits */, 5 /* m_startBeforeSeconds */,
                     25 /* m_minStartBeforeMeters */, 150 /* m_maxStartBeforeMeters */,
                     170 /* m_minDistToSayNotificationMeters */,
                     {200, 400, 600, 800, 1000, 1500, 2000} /* soundedDistancesUnits */,
                     measurement_utils::Units::Metric /* lengthUnits */);
  TEST(!settings2.IsValid(), ());
}

UNIT_TEST(TurnsSound_NotificationDistances)
{
  NotificationManager const unconfigured;
  TEST_EQUAL(unconfigured.GetFirstNotificationDistM(), 0, ());
  TEST_EQUAL(unconfigured.GetSecondNotificationDistM(), 0, ());

  auto slow = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, "{\"then\":\"Then\"}",
      20 /* notificationTimeSecond */, 10.0 /* speedMeterPerSecond */);
  TEST_EQUAL(slow.GetSecondNotificationDistM(), 50, ());
  TEST_EQUAL(slow.GetFirstNotificationDistM(), 250, ());

  auto fast = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, "{\"then\":\"Then\"}",
      20 /* notificationTimeSecond */, 30.0 /* speedMeterPerSecond */);
  TEST_EQUAL(fast.GetSecondNotificationDistM(), 100, ());
  TEST_EQUAL(fast.GetFirstNotificationDistM(), 700, ());
}

UNIT_TEST(TurnsSound_MetersTest)
{
  string const engShortJson =
      "\
      {\
      \"in_600_meters\":\"In 600 meters.\",\
      \"make_a_right_turn\":\"Make a right turn.\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      20 /* notificationTimeSecond */, 30.0 /* speedMeterPerSecond */);

  vector<TurnItemDist> turns = {{{5 /* idx */, CarDirection::TurnRight}, 1000.}};
  vector<string> turnNotifications;

  // Starting nearing the turnItem.
  // 1000 meters till the turn. No sound notifications is required.
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 700 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 700.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 699 meters till the turn. It's time to pronounce the first voice notification.
  // Why? The current speed is 30 meters per seconds. According to correctSettingsMeters
  // we need to play the first voice notification 20 seconds before the turn.
  // Besides that we need 5 seconds (but 100 meters maximum) for playing the notification.
  // So we start playing the first notification when the distance till the turn is less
  // then 20 seconds * 30 meters per seconds + 100 meters = 700 meters.
  turns.front().m_distMeters = 699.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  vector<string> const expectedNotification1 = {{"In 600 meters. Make a right turn."}};
  TEST_EQUAL(turnNotifications, expectedNotification1, ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 650 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 650.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  notificationManager.SetSpeedMetersPerSecond(32.);

  // 150 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 150.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 100 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 100.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 99 meters till the turn. It's time to pronounce the second voice notification.
  turns.front().m_distMeters = 99.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  vector<string> const expectedNotification2 = {{"Make a right turn."}};
  TEST_EQUAL(turnNotifications, expectedNotification2, ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 99 meters till the turn again. No sound notifications is required.
  turns.front().m_distMeters = 99.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 50 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 50.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 0 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 0.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  TEST(notificationManager.IsEnabled(), ());
}

// Test case:
// - Two turns;
// - They are close to each other;
// So the first notification of the second turn shall be skipped.
UNIT_TEST(TurnsSound_MetersTwoTurnsTest)
{
  string const engShortJson =
      "\
      {\
      \"in_600_meters\":\"In 600 meters.\",\
      \"make_a_sharp_right_turn\":\"Make a sharp right turn.\",\
      \"enter_the_roundabout\":\"At the roundabout.\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      20 /* notificationTimeSecond */, 35.0 /* speedMeterPerSecond */);

  vector<TurnItemDist> turns = {{{5 /* idx */, CarDirection::TurnSharpRight}, 800.}};
  vector<string> turnNotifications;

  // Starting nearing the first turn.
  // 800 meters till the turn. No sound notifications is required.
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // 700 meters till the turn. It's time to pronounce the first voice notification.
  // The speed is high.
  // The compensation of
  // NotificationManager::m_startBeforeSeconds/NotificationManager::m_minStartBeforeMeters/
  // NotificationManager::m_maxStartBeforeMeters is not enough.
  // The user will be closer to the turn while pronouncing despite the compensation.
  // So it should be pronounced "In 600 meters."
  turns.front().m_distMeters = 700.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  vector<string> const expectedNotification1 = {{"In 600 meters. Make a sharp right turn."}};
  TEST_EQUAL(turnNotifications, expectedNotification1, ());

  notificationManager.SetSpeedMetersPerSecond(32.);

  // 150 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 150.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // 99 meters till the turn. It's time to pronounce the second voice notification.
  turns.front().m_distMeters = 99.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  vector<string> const expectedNotification2 = {{"Make a sharp right turn."}};
  TEST_EQUAL(turnNotifications, expectedNotification2, ());

  notificationManager.SetSpeedMetersPerSecond(10.);

  // 0 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 0.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());

  vector<TurnItemDist> turns2 = {{{11 /* idx */, CarDirection::EnterRoundAbout, 2 /* exitNum */}, 60.}};

  // Starting nearing the second turn.
  notificationManager.GenerateTurnNotifications(turns2, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // 40 meters till the second turn. It's time to pronounce the second voice notification
  // without the first one.
  turns2.front().m_distMeters = 40.;
  notificationManager.GenerateTurnNotifications(turns2, turnNotifications);
  vector<string> const expectedNotification3 = {{"At the roundabout."}};
  TEST_EQUAL(turnNotifications, expectedNotification3, ());

  TEST(notificationManager.IsEnabled(), ());
}

UNIT_TEST(TurnsSound_FeetTest)
{
  string const engShortJson =
      "\
      {\
      \"in_2000_feet\":\"In 2000 feet.\",\
      \"enter_the_roundabout\":\"At the roundabout.\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Imperial, engShortJson,
      20 /* notificationTimeSecond */, 30.0 /* speedMeterPerSecond */);

  vector<TurnItemDist> turns = {{{7 /* idx */, CarDirection::EnterRoundAbout, 3 /* exitNum */}, 1000.}};
  vector<string> turnNotifications;

  // Starting nearing the turnItem.
  // 1000 meters till the turn. No sound notifications is required.
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // 700 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 700.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // 699 meters till the turn. It's time to pronounce the first voice notification.
  // Why? The current speed is 30 meters per seconds. According to correctSettingsMeters
  // we need to play the first voice notification 20 seconds before the turn.
  // Besides that we need 5 seconds (but 100 meters maximum) for playing the notification.
  // So we start playing the first notification when the distance till the turn is less
  // then 20 seconds * 30 meters per seconds + 100 meters = 700 meters.
  turns.front().m_distMeters = 699.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  vector<string> const expectedNotification1 = {{"In 2000 feet. At the roundabout."}};
  TEST_EQUAL(turnNotifications, expectedNotification1, ());

  // 650 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 650.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // 150 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 150.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // 100 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 100.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // 99 meters till the turn. It's time to pronounce the second voice notification.
  turns.front().m_distMeters = 99.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  vector<string> const expectedNotification2 = {{"At the roundabout."}};
  TEST_EQUAL(turnNotifications, expectedNotification2, ());

  // 99 meters till the turn again. No sound notifications is required.
  turns.front().m_distMeters = 99.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // 50 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 50.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // 0 meters till the turn. No sound notifications is required.
  turns.front().m_distMeters = 0.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ());

  TEST(notificationManager.IsEnabled(), ());
}

UNIT_TEST(TurnsSound_ComposedTurnTest)
{
  string const engShortJson =
      "\
      {\
      \"in_600_meters\":\"In 600 meters.\",\
      \"in_200_meters\":\"In 200 meters.\",\
      \"make_a_right_turn\":\"Turn right.\",\
      \"enter_the_roundabout\":\"At the roundabout.\",\
      \"take_the_2_exit\":\"Take the second exit.\",\
      \"then\":\"Then.\",\
      \"you_have_reached_the_destination\":\"You have reached the destination.\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      30.0 /* notificationTimeSecond */, 20.0 /* speedMeterPerSecond */);

  vector<string> turnNotifications;

  // Starting nearing the first turn.
  // 800 meters till the first turn.
  vector<TurnItemDist> const turns1 = {{{5 /* idx */, CarDirection::TurnRight}, 800. /* m_distMeters */},
                                       {{10 /* idx */, CarDirection::EnterRoundAbout}, 1000. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns1, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 620 meters till the first turn, roundabout 45m further with exit 2.
  turnNotifications.clear();
  vector<TurnItemDist> const turns2 = {
      {{5 /* idx */, CarDirection::TurnRight}, 620. /* m_distMeters */},
      {{10 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 665. /* m_distMeters */},
      {{12 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 720. /* m_distMeters */}};
  vector<string> const expectedNotification2 = {{"In 600 meters. Turn right. Then. At the roundabout. Take the second exit."}};
  notificationManager.GenerateTurnNotifications(turns2, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification2, ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::EnterRoundAbout, ());

  // 300 meters till the first turn.
  turnNotifications.clear();
  vector<TurnItemDist> const turns3 = {{{5 /* idx */, CarDirection::TurnRight}, 300. /* m_distMeters */},
                                       {{10 /* idx */, CarDirection::EnterRoundAbout}, 500. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns3, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::EnterRoundAbout, ());

  // 20 meters till the first turn. Route::GetNextTurns() looks past the roundabout entrance to its
  // exit, so the chained instruction names the exit rather than trailing off at "At the roundabout".
  turnNotifications.clear();
  vector<TurnItemDist> const turns4 = {
      {{5 /* idx */, CarDirection::TurnRight}, 20. /* m_distMeters */},
      {{10 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 220. /* m_distMeters */},
      {{12 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 275. /* m_distMeters */}};
  vector<string> const expectedNotification4 = {{"Turn right. Then. At the roundabout. Take the second exit."}};
  notificationManager.GenerateTurnNotifications(turns4, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification4, ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::EnterRoundAbout, ());

  // After the first turn.
  turnNotifications.clear();
  vector<TurnItemDist> const turns5 = {
      {{10 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 180. /* m_distMeters */},
      {{12 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 235. /* m_distMeters */},
      {{15 /* idx */, CarDirection::ReachedYourDestination}, 1235. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns5, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // Just before the roundabout: the reminder names the exit.
  turnNotifications.clear();
  vector<TurnItemDist> const turns6 = {
      {{10 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 10. /* m_distMeters */},
      {{12 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 65. /* m_distMeters */},
      {{15 /* idx */, CarDirection::ReachedYourDestination}, 1065. /* m_distMeters */}};
  vector<string> const expectedNotification6 = {{"Take the second exit."}};
  notificationManager.GenerateTurnNotifications(turns6, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification6, ());
}

UNIT_TEST(TurnsSound_RoundaboutTurnTest)
{
  string const engShortJson =
      "\
      {\
      \"enter_the_roundabout\":\"At the roundabout.\",\
      \"leave_the_roundabout\":\"Leave the roundabout.\",\
      \"take_the_1_exit\":\"Take the first exit.\",\
      \"take_the_2_exit\":\"Take the second exit.\",\
      \"take_the_4_exit\":\"Take the fourth exit.\",\
      \"in_600_meters\":\"In 600 meters.\",\
      \"in_1_kilometer\":\"In 1 kilometer.\",\
      \"onto\":\"onto\",\
      \"dist_direction_onto_street\":\"%1$s %2$s %3$s %4$s\",\
      \"then\":\"Then.\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      30 /* notificationTimeSecond */, 20.0 /* speedMeterPerSecond */);

  vector<string> turnNotifications;

  // Starting nearing the first turn.
  // 1000 meters till the first turn.
  vector<TurnItemDist> const turns1 = {
      {{5 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 1000. /* m_distMeters */},
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 2000. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns1, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 620 meters till the first turn.
  // Classic roundabout entrance+exit: combined "In X meters, at the roundabout, take the Nth exit".
  vector<TurnItemDist> const turns2 = {
      {{5 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 620. /* m_distMeters */},
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 1620. /* m_distMeters */}};
  vector<string> const expectedNotification2 = {{"In 600 meters. At the roundabout. Take the second exit."}};
  notificationManager.GenerateTurnNotifications(turns2, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification2, ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 3 meters till the first turn — reminder at entrance: "Take the Nth exit".
  vector<TurnItemDist> const turns3 = {
      {{5 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 3. /* m_distMeters */},
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 1003. /* m_distMeters */}};
  vector<string> const expectedNotification3 = {{"Take the second exit."}};
  notificationManager.GenerateTurnNotifications(turns3, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification3, ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 900 meters till the second turn.
  vector<TurnItemDist> const turns4 = {
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 900. /* m_distMeters */},
      {{15 /* idx */, CarDirection::EnterRoundAbout, 1 /* m_exitNum */}, 1900. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns4, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 300 meters till the second turn.
  vector<TurnItemDist> const turns5 = {
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 300. /* m_distMeters */},
      {{15 /* idx */, CarDirection::EnterRoundAbout, 1 /* m_exitNum */}, 1300. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns5, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 3 meters till the exit — small-roundabout exit notifications are suppressed (GPS+TTS
  // latency would deliver the announcement after the user has already exited).
  vector<TurnItemDist> const turns6 = {
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 3. /* m_distMeters */},
      {{15 /* idx */, CarDirection::EnterRoundAbout, 1 /* m_exitNum */}, 1003. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns6, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 5 meters till the third turn — first call fast-forwards, second emits the reminder.
  vector<TurnItemDist> const turns7 = {
      {{15 /* idx */, CarDirection::EnterRoundAbout, 1 /* m_exitNum */}, 5. /* m_distMeters */},
      {{20 /* idx */, CarDirection::LeaveRoundAbout, 1 /* m_exitNum */}, 1005. /* m_distMeters */}};
  vector<string> const expectedNotification7 = {{"Take the first exit."}};
  notificationManager.GenerateTurnNotifications(turns7, turnNotifications);  // The first notification fast forwarding.
  notificationManager.GenerateTurnNotifications(turns7, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification7, ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 900 meters till the 4th turn.
  notificationManager.Reset();
  vector<TurnItemDist> const turns8 = {
      {{25 /* idx */, CarDirection::EnterRoundAbout, 4 /* m_exitNum */}, 900. /* m_distMeters */},
      {{30 /* idx */, CarDirection::LeaveRoundAbout, 4 /* m_exitNum */}, 1200. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns8, turnNotifications);
  TEST(turnNotifications.empty(), ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::None, ());

  // 620 meters till the 4th turn — combined announcement now includes the exit street name.
  vector<TurnItemDist> const turns9 = {
      {{25 /* idx */, CarDirection::EnterRoundAbout, 4 /* m_exitNum */}, 620. /* m_distMeters */},
      {{30 /* idx */, CarDirection::LeaveRoundAbout, 4 /* m_exitNum */}, 1000. /* m_distMeters */}};
  vector<string> const expectedNotification9 = {
      {"In 600 meters. At the roundabout. Take the fourth exit onto Main street"}};
  notificationManager.GenerateTurnNotifications(turns9, turnNotifications,
                                                routing::RouteSegment::RoadNameInfo("Main street"));
  TEST_EQUAL(turnNotifications, expectedNotification9, ());
  TEST_EQUAL(notificationManager.GetSecondTurnNotification(), CarDirection::LeaveRoundAbout, ());
}

// Small roundabout - The turn that follows a roundabout exit should be announced once, whether or not it was
// chained to the roundabout instruction.
UNIT_TEST(TurnsSound_TurnAfterRoundaboutExitTest)
{
  string const engShortJson =
      "\
      {\
      \"enter_the_roundabout\":\"At the roundabout.\",\
      \"leave_the_roundabout\":\"Exit the roundabout.\",\
      \"take_the_2_exit\":\"Take the second exit.\",\
      \"make_a_right_turn\":\"Turn right.\",\
      \"in_300_meters\":\"In 300 meters.\",\
      \"in_600_meters\":\"In 600 meters.\",\
      \"then\":\"Then.\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      30 /* notificationTimeSecond */, 20.0 /* speedMeterPerSecond */);

  vector<string> turnNotifications;

  // SCENARIO 1

  // A turn 300 meters past the exit is chained to the roundabout instruction.
  vector<TurnItemDist> const turns1 = {
      {{5 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 620. /* m_distMeters */},
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 660. /* m_distMeters */},
      {{15 /* idx */, CarDirection::TurnRight}, 960. /* m_distMeters */}};
  vector<string> const expectedNotification1 = {
      {"In 600 meters. At the roundabout. Take the second exit. Then. In 300 meters. Turn right."}};
  notificationManager.GenerateTurnNotifications(turns1, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification1, ());

  // Inside the roundabout. The exit is not called out, and the chained turn is not repeated.
  vector<TurnItemDist> const turns2 = {
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 40. /* m_distMeters */},
      {{15 /* idx */, CarDirection::TurnRight}, 340. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns2, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // Past the exit. The chained turn is not repeated as its own advance notification.
  vector<TurnItemDist> const turns3 = {{{15 /* idx */, CarDirection::TurnRight}, 340. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns3, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // Only the advance notification was skipped. The reminder still fires on the approach, so the
  // driver is told to turn as they reach it.
  vector<TurnItemDist> const turns3AtTheTurn = {{{15 /* idx */, CarDirection::TurnRight}, 90. /* m_distMeters */}};
  vector<string> const expectedNotification3 = {{"Turn right."}};
  notificationManager.GenerateTurnNotifications(turns3AtTheTurn, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification3, ());

  // SCENARIO 2

  // A roundabout announced on its own, with no turn close enough after the exit to chain.
  notificationManager.Reset();
  vector<TurnItemDist> const turns4 = {
      {{20 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 620. /* m_distMeters */},
      {{25 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 660. /* m_distMeters */}};
  vector<string> const expectedNotification4 = {{"In 600 meters. At the roundabout. Take the second exit."}};
  notificationManager.GenerateTurnNotifications(turns4, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification4, ());

  // Inside the roundabout, a turn 50 meters past the exit has appeared (e.g. recalc). It was never chained to
  // anything, so it is announced here on its own rather than going unannounced.
  vector<TurnItemDist> const turns5 = {
      {{25 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 40. /* m_distMeters */},
      {{30 /* idx */, CarDirection::TurnRight}, 90. /* m_distMeters */}};
  vector<string> const expectedNotification5 = {{"Turn right."}};
  notificationManager.GenerateTurnNotifications(turns5, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification5, ());

  // And it is not announced a second time when it becomes the closest turn.
  vector<TurnItemDist> const turns6 = {{{30 /* idx */, CarDirection::TurnRight}, 60. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns6, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // The reminder on the approach is still announced.
  vector<TurnItemDist> const turns6AtTheTurn = {{{30 /* idx */, CarDirection::TurnRight}, 40. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns6AtTheTurn, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification5, ());


  // SCENARIO 3

  // A roundabout announced on its own, then a position update that lands past the exit without the
  // exit ever having been the closest turn. Nothing was chained to the roundabout instruction, so
  // the next turn must still get its own first notification.
  notificationManager.Reset();
  vector<TurnItemDist> const turns7 = {
      {{35 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 620. /* m_distMeters */},
      {{40 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 660. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns7, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification4, ());

  vector<TurnItemDist> const turns8 = {{{45 /* idx */, CarDirection::TurnRight}, 620. /* m_distMeters */}};
  vector<string> const expectedNotification8 = {{"In 600 meters. Turn right."}};
  notificationManager.GenerateTurnNotifications(turns8, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification8, ());
}

// "Exit the roundabout." is never announced with a distance in front of it.
UNIT_TEST(TurnsSound_NoAdvanceRoundaboutExitNotificationTest)
{
  string const engShortJson =
      "\
      {\
      \"enter_the_roundabout\":\"At the roundabout.\",\
      \"leave_the_roundabout\":\"Exit the roundabout.\",\
      \"take_the_2_exit\":\"Take the second exit.\",\
      \"in_200_meters\":\"In 200 meters.\",\
      \"then\":\"Then.\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      30 /* notificationTimeSecond */, 20.0 /* speedMeterPerSecond */);

  vector<string> turnNotifications;

  // The entrance is too close for a first notification, so nothing is announced for it.
  vector<TurnItemDist> const turns1 = {
      {{5 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 50. /* m_distMeters */},
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 350. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns1, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // Inside a large roundabout, 300 meters before the exit. No "In 200 meters. Exit the roundabout."
  vector<TurnItemDist> const turns2 = {
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 300. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns2, turnNotifications);
  TEST(turnNotifications.empty(), ());

  // On a large roundabout the exit is still called out, as a reminder without a distance in front.
  vector<TurnItemDist> const turns3 = {
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 90. /* m_distMeters */}};
  vector<string> const expectedNotification3 = {{"Exit the roundabout."}};
  notificationManager.GenerateTurnNotifications(turns3, turnNotifications);
  TEST_EQUAL(turnNotifications, expectedNotification3, ());

  // On a small roundabout the exit is suppressed: it would arrive after the user has already left.
  notificationManager.Reset();
  vector<TurnItemDist> const turns4 = {
      {{15 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 20. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns4, turnNotifications);
  TEST(turnNotifications.empty(), ());
}

// A turn shortly after a roundabout exit is chained to the roundabout instruction, and carries the
// street name for the turn instead of the exit street name.
UNIT_TEST(TurnsSound_RoundaboutWithCloseTurnTest)
{
  string const engShortJson =
      "\
      {\
      \"enter_the_roundabout\":\"At the roundabout.\",\
      \"leave_the_roundabout\":\"Exit the roundabout.\",\
      \"take_the_2_exit\":\"Take the second exit.\",\
      \"make_a_right_turn\":\"Turn right.\",\
      \"make_a_right_turn_street\":\"Turn right\",\
      \"in_600_meters\":\"In 600 meters.\",\
      \"then\":\"Then.\",\
      \"onto\":\"onto\",\
      \"dist_direction_onto_street\":\"%1$s %2$s %3$s %4$s\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      30 /* notificationTimeSecond */, 20.0 /* speedMeterPerSecond */);

  vector<string> turnNotifications;
  RouteSegment::RoadNameInfo const streetInfo("Maylands Avenue");

  // Turn right 100 meters after the exit, within the chaining threshold. The street name belongs
  // to the turn, not to the roundabout exit.
  vector<TurnItemDist> const turns1 = {
      {{5 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 620. /* m_distMeters */},
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 670. /* m_distMeters */},
      {{15 /* idx */, CarDirection::TurnRight}, 770. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns1, turnNotifications, streetInfo);
  TEST_EQUAL(turnNotifications.size(), 1, (turnNotifications));
  TEST_EQUAL(turnNotifications[0],
             "In 600 meters. At the roundabout. Take the second exit. Then. Turn right onto Maylands Avenue", ());

  // Beyond the threshold the turn is not chained, and the street name goes with the exit instead.
  notificationManager.Reset();
  vector<TurnItemDist> const turns2 = {
      {{5 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 620. /* m_distMeters */},
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 670. /* m_distMeters */},
      {{15 /* idx */, CarDirection::TurnRight}, 1100. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns2, turnNotifications, streetInfo);
  TEST_EQUAL(turnNotifications.size(), 1, (turnNotifications));
  TEST(turnNotifications[0].find("Maylands Avenue") != string::npos, (turnNotifications[0]));
}

// Two consecutive roundabouts.
UNIT_TEST(TurnsSound_ConsecutiveRoundaboutsTest)
{
  string const engShortJson =
      "\
      {\
      \"enter_the_roundabout\":\"At the roundabout.\",\
      \"leave_the_roundabout\":\"Exit the roundabout.\",\
      \"take_the_2_exit\":\"Take the second exit.\",\
      \"take_the_3_exit\":\"Take the third exit.\",\
      \"in_600_meters\":\"In 600 meters.\",\
      \"then\":\"Then.\",\
      \"onto\":\"onto\",\
      \"dist_direction_onto_street\":\"%1$s %2$s %3$s %4$s\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      30 /* notificationTimeSecond */, 20.0 /* speedMeterPerSecond */);

  vector<string> turnNotifications;
  RouteSegment::RoadNameInfo const streetInfo("High Street");

  // First roundabout at 620 m, second 80 m past its exit.
  vector<TurnItemDist> const turns1 = {
      {{5 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 620. /* m_distMeters */},
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 670. /* m_distMeters */},
      {{15 /* idx */, CarDirection::EnterRoundAbout, 3 /* m_exitNum */}, 750. /* m_distMeters */},
      {{20 /* idx */, CarDirection::LeaveRoundAbout, 3 /* m_exitNum */}, 800. /* m_distMeters */}};
  vector<string> const expectedNotification1 = {
      {"In 600 meters. At the roundabout. Take the second exit. Then. At the roundabout. Take the third exit."}};
  notificationManager.GenerateTurnNotifications(turns1, turnNotifications, streetInfo);
  TEST_EQUAL(turnNotifications, expectedNotification1, ());

  // The reminder at the entrance chains the second roundabout the same way.
  vector<TurnItemDist> const turns2 = {
      {{5 /* idx */, CarDirection::EnterRoundAbout, 2 /* m_exitNum */}, 5. /* m_distMeters */},
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 55. /* m_distMeters */},
      {{15 /* idx */, CarDirection::EnterRoundAbout, 3 /* m_exitNum */}, 95. /* m_distMeters */},
      {{20 /* idx */, CarDirection::LeaveRoundAbout, 3 /* m_exitNum */}, 145. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns2, turnNotifications, streetInfo);
  TEST_EQUAL(turnNotifications.size(), 1, (turnNotifications));
  TEST(turnNotifications[0].find("second exit") != string::npos, (turnNotifications[0]));
  TEST(turnNotifications[0].find("third exit") != string::npos, (turnNotifications[0]));
  TEST(turnNotifications[0].find("Then") != string::npos, (turnNotifications[0]));
}

// Inside the first roundabout with a second one close behind its exit.
UNIT_TEST(TurnsSound_InsideRoundaboutApproachingSecondTest)
{
  string const engShortJson =
      "\
      {\
      \"enter_the_roundabout\":\"At the roundabout.\",\
      \"leave_the_roundabout\":\"Exit the roundabout.\",\
      \"take_the_2_exit\":\"Take the second exit.\",\
      \"take_the_3_exit\":\"Take the third exit.\",\
      \"in_600_meters\":\"In 600 meters.\",\
      \"then\":\"Then.\",\
      \"onto\":\"onto\",\
      \"dist_direction_onto_street\":\"%1$s %2$s %3$s %4$s\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      30 /* notificationTimeSecond */, 20.0 /* speedMeterPerSecond */);

  vector<string> turnNotifications;
  RouteSegment::RoadNameInfo const streetInfo("High Street");

  // The exit call-out is never announced with a distance in front of it: the advance
  // instruction was already given as "at the roundabout, take the Nth exit" at the entrance
  // It is announced as a reminder, once the exit is close enough.
  vector<TurnItemDist> const turns1 = {
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 620. /* m_distMeters */},
      {{15 /* idx */, CarDirection::EnterRoundAbout, 3 /* m_exitNum */}, 700. /* m_distMeters */},
      {{20 /* idx */, CarDirection::LeaveRoundAbout, 3 /* m_exitNum */}, 750. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns1, turnNotifications, streetInfo);
  TEST(turnNotifications.empty(), (turnNotifications));

  // 65 m from the exit: close enough for the reminder, and still beyond the 60 m at which the exit
  // call-out is suppressed. The second roundabout is chained to it.
  vector<TurnItemDist> const turns2 = {
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 65. /* m_distMeters */},
      {{15 /* idx */, CarDirection::EnterRoundAbout, 3 /* m_exitNum */}, 145. /* m_distMeters */},
      {{20 /* idx */, CarDirection::LeaveRoundAbout, 3 /* m_exitNum */}, 195. /* m_distMeters */}};
  vector<string> const expectedNotification2 = {{"Exit the roundabout. Then. At the roundabout. Take the third exit."}};
  notificationManager.GenerateTurnNotifications(turns2, turnNotifications, streetInfo);
  TEST_EQUAL(turnNotifications, expectedNotification2, ());

  // A new roundabout, its exit 620 m ahead. Nothing is announced: a roundabout exit never gets a
  // distance-prefixed advance notification, and it is too early for the reminder.
  //

  vector<TurnItemDist> const turns3 = {
      {{25 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 620. /* m_distMeters */},
      {{30 /* idx */, CarDirection::EnterRoundAbout, 3 /* m_exitNum */}, 700. /* m_distMeters */},
      {{35 /* idx */, CarDirection::LeaveRoundAbout, 3 /* m_exitNum */}, 750. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns3, turnNotifications, streetInfo);
  TEST(turnNotifications.empty(), (turnNotifications));

  // At that exit (5 m away) the call-out is suppressed, but nothing has been said about the
  // roundabout that follows it, so it is announced on its own.
  vector<TurnItemDist> const turns4 = {
      {{25 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 5. /* m_distMeters */},
      {{30 /* idx */, CarDirection::EnterRoundAbout, 3 /* m_exitNum */}, 85. /* m_distMeters */},
      {{35 /* idx */, CarDirection::LeaveRoundAbout, 3 /* m_exitNum */}, 135. /* m_distMeters */}};
  vector<string> const expectedNotification4 = {{"At the roundabout. Take the third exit."}};
  notificationManager.GenerateTurnNotifications(turns4, turnNotifications, streetInfo);
  TEST_EQUAL(turnNotifications, expectedNotification4, ());

  // Not repeated on the next position update at the same exit.
  vector<TurnItemDist> const turns5 = {
      {{25 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 3. /* m_distMeters */},
      {{30 /* idx */, CarDirection::EnterRoundAbout, 3 /* m_exitNum */}, 83. /* m_distMeters */},
      {{35 /* idx */, CarDirection::LeaveRoundAbout, 3 /* m_exitNum */}, 133. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns5, turnNotifications, streetInfo);
  TEST(turnNotifications.empty(), (turnNotifications));
}

// Inside a small roundabout, closer to its exit than the suppression threshold, with a second
// roundabout shortly after it. The exit call-out stays suppressed, but the second roundabout must
// still be announced.
UNIT_TEST(TurnsSound_SmallRoundaboutExitWithCloseSecondRoundaboutTest)
{
  string const engShortJson =
      "\
      {\
      \"enter_the_roundabout\":\"At the roundabout.\",\
      \"leave_the_roundabout\":\"Exit the roundabout.\",\
      \"take_the_2_exit\":\"Take the second exit.\",\
      \"take_the_3_exit\":\"Take the third exit.\",\
      \"then\":\"Then.\",\
      \"onto\":\"onto\",\
      \"dist_direction_onto_street\":\"%1$s %2$s %3$s %4$s\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      30 /* notificationTimeSecond */, 20.0 /* speedMeterPerSecond */);

  vector<string> turnNotifications;
  RouteSegment::RoadNameInfo const streetInfo("High Street");

  vector<TurnItemDist> const turns1 = {
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 40. /* m_distMeters */},
      {{15 /* idx */, CarDirection::EnterRoundAbout, 3 /* m_exitNum */}, 90. /* m_distMeters */},
      {{20 /* idx */, CarDirection::LeaveRoundAbout, 3 /* m_exitNum */}, 140. /* m_distMeters */}};
  vector<string> const expectedNotification1 = {{"At the roundabout. Take the third exit."}};
  notificationManager.GenerateTurnNotifications(turns1, turnNotifications, streetInfo);
  TEST_EQUAL(turnNotifications, expectedNotification1, ());

  // Not repeated on the next position update while still at the same exit.
  vector<TurnItemDist> const turns2 = {
      {{10 /* idx */, CarDirection::LeaveRoundAbout, 2 /* m_exitNum */}, 20. /* m_distMeters */},
      {{15 /* idx */, CarDirection::EnterRoundAbout, 3 /* m_exitNum */}, 70. /* m_distMeters */},
      {{20 /* idx */, CarDirection::LeaveRoundAbout, 3 /* m_exitNum */}, 120. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns2, turnNotifications, streetInfo);
  TEST(turnNotifications.empty(), (turnNotifications));

  // And not again as its own first notification once it becomes the closest turn.
  vector<TurnItemDist> const turns3 = {
      {{15 /* idx */, CarDirection::EnterRoundAbout, 3 /* m_exitNum */}, 50. /* m_distMeters */},
      {{20 /* idx */, CarDirection::LeaveRoundAbout, 3 /* m_exitNum */}, 100. /* m_distMeters */}};
  notificationManager.GenerateTurnNotifications(turns3, turnNotifications, streetInfo);
  TEST(turnNotifications.empty(), (turnNotifications));
}


// A slight turn with another turn just after it carries no street name either
UNIT_TEST(TurnsSound_SlightTurnWithCloseSecondTurnTest)
{
  string const engShortJson =
      "\
      {\
      \"make_a_slight_right_turn\":\"Slight right.\",\
      \"make_a_slight_right_turn_street\":\"Slight right\",\
      \"make_a_right_turn\":\"Turn right.\",\
      \"in_600_meters\":\"In 600 meters.\",\
      \"then\":\"Then.\",\
      \"onto\":\"onto\",\
      \"dist_direction_onto_street\":\"%1$s %2$s %3$s %4$s\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      30 /* notificationTimeSecond */, 20.0 /* speedMeterPerSecond */);

  vector<string> turnNotifications;
  RouteSegment::RoadNameInfo const streetInfo("High Street");

  vector<TurnItemDist> const turns1 = {
      {{5 /* idx */, CarDirection::TurnSlightRight}, 620. /* m_distMeters */},
      {{10 /* idx */, CarDirection::TurnRight}, 680. /* m_distMeters */}};
  vector<string> const expectedNotification1 = {{"In 600 meters. Slight right. Then. Turn right."}};
  notificationManager.GenerateTurnNotifications(turns1, turnNotifications, streetInfo);
  TEST_EQUAL(turnNotifications, expectedNotification1, ());

  // With nothing immediately after it, the slight turn keeps the street name.
  notificationManager.Reset();
  vector<TurnItemDist> const turns2 = {
      {{15 /* idx */, CarDirection::TurnSlightRight}, 620. /* m_distMeters */},
      {{20 /* idx */, CarDirection::TurnRight}, 1100. /* m_distMeters */}};
  vector<string> const expectedNotification2 = {{"In 600 meters slight right onto High Street"}};
  notificationManager.GenerateTurnNotifications(turns2, turnNotifications, streetInfo);
  TEST_EQUAL(turnNotifications, expectedNotification2, ());
}

UNIT_TEST(GetJsonBufferTest)
{
  string const localeNameEn = "en";
  string jsonBuffer;
  TEST(GetJsonBuffer(platform::TextSource::TtsSound, localeNameEn, jsonBuffer), ());
  TEST(!jsonBuffer.empty(), ());

  string const localeNameRu = "ru";
  jsonBuffer.clear();
  TEST(GetJsonBuffer(platform::TextSource::TtsSound, localeNameRu, jsonBuffer), ());
  TEST(!jsonBuffer.empty(), ());
}

// PiMaps: the voice log line has no street names, refs or destinations.
UNIT_TEST(PiMapsVoiceLogWithoutNames)
{
  RouteSegment::RoadNameInfo street("Bahnhofstrasse");
  TEST_EQUAL(NotificationManager::VoiceLogText("In 200 meters turn right onto Bahnhofstrasse.", street),
             "In 200 meters turn right onto <via>.", ());

  RouteSegment::RoadNameInfo exit;
  exit.m_junction_ref = "55";
  exit.m_destination_ref = "A1";
  exit.m_destination = "Zürich-Nord";
  TEST_EQUAL(NotificationManager::VoiceLogText("In 2 kilometers take exit 55; A1; Zürich-Nord.", exit),
             "In 2 kilometers take exit <via>.", ());
  TEST_EQUAL(NotificationManager::VoiceLogText("Keep right.", {}), "Keep right.", ());
}

// PiMaps (dev-42: "Go straight" many times on a straight road, "Keep right" many times before it): straight and
// slight turns on the same road are not said; real choices are.
UNIT_TEST(PiMapsStraightVoiceSilence)
{
  using routing::turns::VoiceSilence;
  using routing::turns::sound::StraightVoiceSilence;
  using routing::turns::sound::VoiceRoad;
  using ftypes::HighwayClass;

  // A straight motorway with 5 ramps: nothing said (with or without a ref).
  VoiceRoad const a1{"", "A1", HighwayClass::Motorway, false};
  VoiceRoad const unnamed{"", "", HighwayClass::Motorway, false};
  int said = 0;
  for (int ramp = 0; ramp < 5; ++ramp)
  {
    said += StraightVoiceSilence(a1, a1, true /* otherWaysAllLinks */) == VoiceSilence::None ? 1 : 0;
    said += StraightVoiceSilence(unnamed, unnamed, true) == VoiceSilence::None ? 1 : 0;
  }
  TEST_EQUAL(said, 0, ());
  TEST_EQUAL(StraightVoiceSilence(unnamed, unnamed, true), VoiceSilence::MainCarriageway, ());

  // The A1 / A3 fork: the ref changes, said.
  VoiceRoad const a3{"", "A3", HighwayClass::Motorway, false};
  TEST_EQUAL(StraightVoiceSilence(a1, a3, false), VoiceSilence::None, ());
  // Same street name, the class does not drop: silent; to a smaller road: said; another street: said.
  VoiceRoad const mainPrimary{"Hauptstrasse", "", HighwayClass::Primary, false};
  TEST_EQUAL(StraightVoiceSilence(mainPrimary, mainPrimary, false), VoiceSilence::SameRoad, ());
  TEST_EQUAL(StraightVoiceSilence(mainPrimary, {"Hauptstrasse", "", HighwayClass::Tertiary, false}, false),
             VoiceSilence::None, ());
  TEST_EQUAL(StraightVoiceSilence(mainPrimary, {"Seestrasse", "", HighwayClass::Primary, false}, false),
             VoiceSilence::None, ());
  // Same ref, the street name of the stretch changes: the same road.
  TEST_EQUAL(StraightVoiceSilence({"Nordring", "A1", HighwayClass::Motorway, false},
                                  {"Südring", "A1", HighwayClass::Motorway, false}, false),
             VoiceSilence::SameRoad, ());
  // Onto a ramp: said.
  TEST_EQUAL(StraightVoiceSilence(a1, {"", "", HighwayClass::Motorway, true}, false), VoiceSilence::None, ());

  // Never twice the same phrase on the same road within 2 km.
  using routing::turns::sound::IsRepeatedStraightPhrase;
  TEST(IsRepeatedStraightPhrase(CarDirection::TurnSlightRight, "A1", 800.0, CarDirection::TurnSlightRight, "A1"), ());
  TEST(!IsRepeatedStraightPhrase(CarDirection::TurnSlightRight, "A1", 2500.0, CarDirection::TurnSlightRight, "A1"),
       ());
  TEST(!IsRepeatedStraightPhrase(CarDirection::TurnSlightRight, "A1", 800.0, CarDirection::TurnSlightRight, "A3"),
       ());
  TEST(!IsRepeatedStraightPhrase(CarDirection::TurnRight, "A1", 100.0, CarDirection::TurnRight, "A1"),
       ("real turns are never muted"));
}

// The voice skips silent turns; the next real turn is said as before, and the screen still gets every turn.
UNIT_TEST(PiMapsSilentTurnsNotSaid)
{
  string const engShortJson =
      "\
      {\
      \"in_600_meters\":\"In 600 meters.\",\
      \"go_straight\":\"Go straight.\",\
      \"make_a_right_turn\":\"Make a right turn.\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      20 /* notificationTimeSecond */, 30.0 /* speedMeterPerSecond */);

  routing::turns::TurnItem straight(3 /* idx */, CarDirection::GoStraight);
  straight.m_voiceSilence = routing::turns::VoiceSilence::SameRoad;
  vector<TurnItemDist> turns = {{straight, 50.}, {{5 /* idx */, CarDirection::TurnRight}, 699.}};
  vector<string> turnNotifications;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  vector<string> const expected = {{"In 600 meters. Make a right turn."}};
  TEST_EQUAL(turnNotifications, expected, ("the silent GoStraight is skipped"));
  turns.front().m_distMeters = 5.;
  turns.back().m_distMeters = 99.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  vector<string> const expected2 = {{"Make a right turn."}};
  TEST_EQUAL(turnNotifications, expected2, ());
}

// PiMaps: after a maneuver said at the turn, if the next one is more than 2 km away, once "Continue for X km".
UNIT_TEST(PiMapsContinueFor)
{
  using routing::turns::sound::RoundContinueForKm;
  TEST_EQUAL(RoundContinueForKm(2100.0), 2, ());
  TEST_EQUAL(RoundContinueForKm(3400.0), 3, ());
  TEST_EQUAL(RoundContinueForKm(6000.0), 5, ());
  TEST_EQUAL(RoundContinueForKm(8000.0), 10, ());
  TEST_EQUAL(RoundContinueForKm(14000.0), 10, ());
  TEST_EQUAL(RoundContinueForKm(26000.0), 30, ());
  TEST_EQUAL(RoundContinueForKm(400000.0), 100, ());

  string const engShortJson =
      "\
      {\
      \"in_600_meters\":\"In 600 meters.\",\
      \"make_a_right_turn\":\"Make a right turn.\",\
      \"make_a_left_turn\":\"Make a left turn.\",\
      \"continue_for\":\"Continue for %1$s.\",\
      \"dist_5_kilometers\":\"5 kilometers\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      20 /* notificationTimeSecond */, 30.0 /* speedMeterPerSecond */);
  notificationManager.EnablePiMapsVoiceForTesting();

  vector<string> turnNotifications;
  vector<TurnItemDist> turns = {{{5 /* idx */, CarDirection::TurnRight}, 99.},
                                {{9 /* idx */, CarDirection::TurnLeft}, 5300.}};
  // Already at the turn: only the phrase at the turn.
  notificationManager.SetNowForTesting(1000.0);
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST_EQUAL(turnNotifications, vector<string>{"Make a right turn."}, ());

  // The right turn is passed (10 s later): the left one is 5.2 km away.
  notificationManager.SetNowForTesting(1010.0);
  turns = {{{9 /* idx */, CarDirection::TurnLeft}, 5200.}};
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST_EQUAL(turnNotifications, vector<string>{"Continue for 5 kilometers."}, ());
  turns.front().m_distMeters = 5100.;
  notificationManager.GenerateTurnNotifications(turns, turnNotifications);
  TEST(turnNotifications.empty(), ("said once"));
}

// PiMaps: notices by road type, like Google Maps. Motorway: ~2 km, ~500 m and at the turn (3 phrases);
// extra-urban: ~500 m and at the turn; city: ~200 m and at the turn (2 phrases).
namespace
{
vector<string> DriveTo(routing::turns::TurnItem const & turn, double speedMps, double fromM)
{
  string const json =
      "\
      {\
      \"in_200_meters\":\"In 200 meters.\",\
      \"in_300_meters\":\"In 300 meters.\",\
      \"in_500_meters\":\"In 500 meters.\",\
      \"in_600_meters\":\"In 600 meters.\",\
      \"in_700_meters\":\"In 700 meters.\",\
      \"in_2_kilometers\":\"In 2 kilometers.\",\
      \"exit\":\"Exit.\",\
      \"go_straight\":\"Go straight.\",\
      \"make_a_right_turn\":\"Make a right turn.\"\
      }";
  // The app's settings (see NotificationManager::NotificationManager and SetLengthUnits).
  auto manager = NotificationManager::CreateNotificationManagerForTesting(
      8 /* startBeforeSeconds */, 35 /* minStartBeforeMeters */, 150 /* maxStartBeforeMeters */,
      170 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, json,
      30 /* notificationTimeSecond */, speedMps);
  manager.EnablePiMapsVoiceForTesting();
  vector<string> said;
  vector<TurnItemDist> turns = {{turn, fromM}};
  double t = 1000.0;
  for (double d = fromM; d > 0.0; d -= speedMps, t += 1.0)
  {
    manager.SetNowForTesting(t);
    turns.front().m_distMeters = d;
    vector<string> out;
    manager.GenerateTurnNotifications(turns, out);
    said.insert(said.end(), out.begin(), out.end());
  }
  return said;
}
}  // namespace

UNIT_TEST(PiMapsVoiceNoticesByRoadType)
{
  using routing::turns::sound::GetVoiceRoadType;
  using routing::turns::sound::VoiceRoadType;
  TEST_EQUAL(GetVoiceRoadType(true, 10.0), VoiceRoadType::Highway, ());
  TEST_EQUAL(GetVoiceRoadType(false, 85.0 / 3.6), VoiceRoadType::Highway, ());
  TEST_EQUAL(GetVoiceRoadType(false, 65.0 / 3.6), VoiceRoadType::ExtraUrban, ());
  TEST_EQUAL(GetVoiceRoadType(false, 40.0 / 3.6), VoiceRoadType::City, ());

  routing::turns::TurnItem exit(7 /* idx */, CarDirection::ExitHighwayToRight);
  exit.m_fromMainRoad = true;
  auto const motorway = DriveTo(exit, 120.0 / 3.6, 4000.0);
  TEST_EQUAL(motorway, (vector<string>{"In 2 kilometers. Exit.", "In 500 meters. Exit.", "Exit."}), ());

  routing::turns::TurnItem const right(7 /* idx */, CarDirection::TurnRight);
  auto const extraUrban = DriveTo(right, 70.0 / 3.6, 3000.0);
  TEST_EQUAL(extraUrban, (vector<string>{"In 500 meters. Make a right turn.", "Make a right turn."}), ());

  auto const city = DriveTo(right, 40.0 / 3.6, 1000.0);
  TEST_EQUAL(city, (vector<string>{"In 200 meters. Make a right turn.", "Make a right turn."}), ());
}

// PiMaps: an exit is said with its side; a locale without it says the plain exit; a slight exit from a road that is
// not a motorway or trunk is "keep right".
UNIT_TEST(PiMapsExitWithSide)
{
  string itJson;
  TEST(GetJsonBuffer(platform::TextSource::TtsSound, "it", itJson), ());
  auto manager = NotificationManager::CreateNotificationManagerForTesting(
      8 /* startBeforeSeconds */, 35 /* minStartBeforeMeters */, 150 /* maxStartBeforeMeters */,
      170 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, itJson,
      30 /* notificationTimeSecond */, 25.0 /* speedMeterPerSecond */);
  manager.SetLocaleWithJsonForTesting(itJson, "it");
  manager.EnablePiMapsVoiceForTesting();

  routing::turns::TurnItem exit(7 /* idx */, CarDirection::ExitHighwayToRight);
  exit.m_fromMainRoad = true;
  vector<TurnItemDist> turns = {{exit, 100.}};
  vector<string> said;
  manager.SetNowForTesting(1000.0);
  manager.GenerateTurnNotifications(turns, said);
  TEST_EQUAL(said, vector<string>{"Prendi l'uscita a destra."}, ());

  routing::turns::TurnItem keep(9 /* idx */, CarDirection::ExitHighwayToRight);
  keep.m_voiceKeepSide = true;
  manager.SetNowForTesting(1030.0);
  turns = {{keep, 100.}};
  manager.GenerateTurnNotifications(turns, said);
  TEST_EQUAL(said, vector<string>{"Tieni la destra."}, ());

  // A locale without exit_right / exit_left.
  string const oldJson = "{\"exit\":\"Exit.\"}";
  manager.SetLocaleWithJsonForTesting(oldJson, "xx");
  routing::turns::TurnItem exit2(11 /* idx */, CarDirection::ExitHighwayToRight);
  turns = {{exit2, 100.}};
  manager.GenerateTurnNotifications(turns, said);
  TEST_EQUAL(said, vector<string>{"Exit."}, ());
}

// PiMaps: clearer Italian phrases, as the voice says them.
UNIT_TEST(PiMapsItalianPhrases)
{
  string itJson;
  TEST(GetJsonBuffer(platform::TextSource::TtsSound, "it", itJson), ());
  auto manager = NotificationManager::CreateNotificationManagerForTesting(
      8 /* startBeforeSeconds */, 35 /* minStartBeforeMeters */, 150 /* maxStartBeforeMeters */,
      170 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, itJson,
      30 /* notificationTimeSecond */, 11.0 /* speedMeterPerSecond, city */);
  manager.SetLocaleWithJsonForTesting(itJson, "it");
  manager.EnablePiMapsVoiceForTesting();

  double now = 1000.0;
  auto const sayAt = [&manager, &now](uint32_t idx, CarDirection dir, double distM)
  {
    now += 20.0;  // the phrases are far apart (kPhraseMinGapSec)
    manager.SetNowForTesting(now);
    vector<TurnItemDist> turns = {{{idx, dir}, distM}};
    vector<string> said;
    manager.GenerateTurnNotifications(turns, said);
    return said.empty() ? string() : said.front();
  };
  TEST_EQUAL(sayAt(3, CarDirection::TurnSharpRight, 20.), "Svolta stretta a destra.", ());
  TEST_EQUAL(sayAt(5, CarDirection::TurnSharpLeft, 20.), "Svolta stretta a sinistra.", ());
  TEST_EQUAL(sayAt(7, CarDirection::TurnSlightLeft, 20.), "Tieni la sinistra.", ());
  TEST_EQUAL(sayAt(9, CarDirection::UTurnLeft, 20.), "Fai inversione a U.", ());
  // "Tra duecento metri arriverai a destinazione."
  TEST_EQUAL(sayAt(11, CarDirection::ReachedYourDestination, 230.), "Tra duecento metri arriverai a destinazione.", ());

  // Exit number with the street names on.
  RouteSegment::RoadNameInfo exit;
  exit.m_junction_ref = "55";
  exit.m_destination = "Zurigo";
  vector<TurnItemDist> turns = {{{13 /* idx */, CarDirection::ExitHighwayToRight}, 20.}};
  vector<string> said;
  manager.GenerateTurnNotifications(turns, said, exit);
  TEST(!said.empty() && said.front().rfind("Prendi l'uscita 55", 0) == 0, (said));
}

// PiMaps: a real fork is always said, even when the route stays on the same road.
UNIT_TEST(PiMapsForkIsSaid)
{
  using routing::turns::VoiceSilence;
  using routing::turns::sound::IsCompetingWay;
  using routing::turns::sound::StraightVoiceSilence;
  using routing::turns::sound::VoiceRoad;
  using ftypes::HighwayClass;

  // The A1 splits: the route keeps right on the A1 (5 degrees right), the A3 goes left 5 degrees: said.
  VoiceRoad const a1{"", "A1", HighwayClass::Motorway, false};
  bool const a3Fork = IsCompetingWay(HighwayClass::Motorway, 5.0, HighwayClass::Motorway, false, -5.0);
  TEST(a3Fork, ());
  TEST_EQUAL(StraightVoiceSilence(a1, a1, false, a3Fork), VoiceSilence::None, ());

  // A1 -> A1 with only a ramp 10 degrees away: silent, as before.
  bool const ramp = IsCompetingWay(HighwayClass::Motorway, 0.0, HighwayClass::Motorway, true /* link */, 10.0);
  TEST(!ramp, ());
  TEST_NOT_EQUAL(StraightVoiceSilence(a1, a1, true, ramp), VoiceSilence::None, ());

  // Hauptstrasse -> Hauptstrasse with another primary 15 degrees away: said.
  VoiceRoad const haupt{"Hauptstrasse", "", HighwayClass::Primary, false};
  bool const primary = IsCompetingWay(HighwayClass::Primary, 0.0, HighwayClass::Primary, false, 15.0);
  TEST(primary, ());
  TEST_EQUAL(StraightVoiceSilence(haupt, haupt, false, primary), VoiceSilence::None, ());

  // ... with a residential street 15 degrees away: silent.
  bool const residential = IsCompetingWay(HighwayClass::Primary, 0.0, HighwayClass::LivingStreet, false, 15.0);
  TEST(!residential, ());
  TEST_EQUAL(StraightVoiceSilence(haupt, haupt, false, residential), VoiceSilence::SameRoad, ());

  // A way at 60 degrees is a turn-off, not a fork; angles wrap around 180.
  TEST(!IsCompetingWay(HighwayClass::Primary, 0.0, HighwayClass::Primary, false, 60.0), ());
  TEST(IsCompetingWay(HighwayClass::Primary, 175.0, HighwayClass::Primary, false, -170.0), ());
}

// PiMaps: every voice language has the new phrases (exit side, "Continue for X km" and its distances).
UNIT_TEST(PiMapsNewPhrasesInEveryLanguage)
{
  std::vector<std::string> const distances = {"2", "3", "5", "10", "20", "30", "40", "50", "60", "70", "80", "90",
                                               "100"};
  // The distances "Continue for X km" can say.
  for (double m : {2100.0, 3400.0, 6000.0, 8000.0, 26000.0, 54000.0, 400000.0})
  {
    auto const km = strings::to_string(routing::turns::sound::RoundContinueForKm(m));
    TEST(std::find(distances.begin(), distances.end(), km) != distances.end(), (km));
  }

  size_t languages = 0;
  std::string const dir = GetPlatform().ResourcesDir() + "sound-strings";
  for (auto const & entry : std::filesystem::directory_iterator(dir))
  {
    std::string name = entry.path().filename().string();
    if (name.size() < 6 || name.substr(name.size() - 5) != ".json")
      continue;
    std::string const locale = name.substr(0, name.size() - 5);
    std::string json;
    TEST(GetJsonBuffer(platform::TextSource::TtsSound, locale, json), (locale));
    auto const text = platform::ForTestingGetTextByIdFactory(json, locale);
    TEST(text, (locale));
    // Partial locales (a few regional overrides) are not voice languages of their own.
    if ((*text)("make_a_right_turn").empty())
      continue;
    ++languages;
    TEST(!(*text)("exit_right").empty(), (locale));
    TEST(!(*text)("exit_left").empty(), (locale));
    TEST_NOT_EQUAL((*text)("continue_for").find("%1$s"), std::string::npos, (locale));
    TEST_NOT_EQUAL((*text)("at_roundabout_take_exit").find("%1$s"), std::string::npos, (locale));
    TEST_NOT_EQUAL((*text)("at_next_roundabout_take_exit").find("%1$s"), std::string::npos, (locale));
    TEST(!(*text)("ramp_right").empty(), (locale));
    TEST(!(*text)("ramp_left").empty(), (locale));
    for (auto const & km : distances)
      TEST(!(*text)("dist_" + km + "_kilometers").empty(), (locale, km));
  }
  TEST_GREATER(languages, 40, ());
}

// PiMaps (dev-43: "in 700 m" after a re-plan, "in 500 m" 7 s later): two notices with a distance of the same
// maneuver at least 20 s and 300 m apart; the phrase at the turn always comes.
UNIT_TEST(PiMapsNoticesNotTooClose)
{
  routing::turns::TurnItem exit(7 /* idx */, CarDirection::ExitHighwayToRight);
  exit.m_fromMainRoad = true;
  // A re-plan puts the exit 700 m ahead at 90 km/h.
  auto const said = DriveTo(exit, 25.0, 700.0);
  TEST_EQUAL(said, (vector<string>{"In 700 meters. Exit.", "Exit."}), ());
}

// PiMaps (dev-43: "Continue for 3 km", then "In 2 km" 34 s later): only if the next notice is not close.
UNIT_TEST(PiMapsContinueForOnlyIfUseful)
{
  using routing::turns::sound::IsContinueForWorthSaying;
  // Motorway at 100 km/h: the next maneuver 3 km away, its first notice at 2 km: not said.
  TEST(!IsContinueForWorthSaying(3000.0, 2000.0, 27.8), ());
  // 4 km away: 2 km before the notice, about 69 s: said.
  TEST(IsContinueForWorthSaying(4000.0, 2000.0, 27.8), ());
  // 3.6 km at 130 km/h: 1.6 km before the notice but only about 41 s: not said.
  TEST(!IsContinueForWorthSaying(3600.0, 2000.0, 36.1), ());
  // City: next turn 2.5 km away, notice at 200 m, 50 km/h: said.
  TEST(IsContinueForWorthSaying(2500.0, 200.0, 13.9), ());
  // Under 2 km: never.
  TEST(!IsContinueForWorthSaying(1900.0, 200.0, 13.9), ());
}

// PiMaps (dev-43: "go straight" 3 times at a motorway fork): going straight gets ~500 m and the phrase at the turn,
// also at a real fork; turns and exits keep 3 phrases on a motorway.
UNIT_TEST(PiMapsGoStraightTwoPhrases)
{
  routing::turns::TurnItem straight(7 /* idx */, CarDirection::GoStraight);
  straight.m_fromMainRoad = true;
  straight.m_competingWay = true;
  auto const said = DriveTo(straight, 120.0 / 3.6, 4000.0);
  TEST_EQUAL(said, (vector<string>{"In 500 meters. Go straight.", "Go straight."}), ());

  routing::turns::TurnItem exit(9 /* idx */, CarDirection::ExitHighwayToRight);
  exit.m_fromMainRoad = true;
  TEST_EQUAL(DriveTo(exit, 120.0 / 3.6, 4000.0).size(), 3, ());
}

// PiMaps (dev-43: "Voice: Tra quattrocento metri Gira a destra. | turn GoStraight idx 96" with idx 96 silent): the
// log line names the turn that was said.
UNIT_TEST(PiMapsVoicedTurnIsTheSaidOne)
{
  string const engShortJson =
      "\
      {\
      \"in_600_meters\":\"In 600 meters.\",\
      \"make_a_right_turn\":\"Make a right turn.\"\
      }";
  auto notificationManager = NotificationManager::CreateNotificationManagerForTesting(
      5 /* startBeforeSeconds */, 10 /* minStartBeforeMeters */, 100 /* maxStartBeforeMeters */,
      100 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, engShortJson,
      20 /* notificationTimeSecond */, 30.0 /* speedMeterPerSecond */);

  routing::turns::TurnItem straight(96 /* idx */, CarDirection::GoStraight);
  straight.m_voiceSilence = routing::turns::VoiceSilence::SameRoad;
  vector<TurnItemDist> turns = {{straight, 50.}, {{98 /* idx */, CarDirection::TurnRight}, 699.}};
  vector<string> said;
  notificationManager.GenerateTurnNotifications(turns, said);
  TEST_EQUAL(said, vector<string>{"In 600 meters. Make a right turn."}, ());
  auto const * voiced = notificationManager.GetVoicedTurn();
  TEST(voiced, ());
  TEST_EQUAL(voiced->m_turnItem.m_turn, CarDirection::TurnRight, ());
  TEST_EQUAL(voiced->m_turnItem.m_index, 98, ());
  TEST_ALMOST_EQUAL_ABS(voiced->m_distMeters, 699., 1e-6, ());
}

// PiMaps (dev-44, 12.12): the voice on the ramps of a motorway exit. A route of turns at fixed positions, driven at
// |speedAt(position)| m/s, one call per second; what is said, with the position and the time.
namespace
{
struct RouteTurn
{
  routing::turns::TurnItem m_turn;
  double m_atM;
};
struct SaidPhrase
{
  string m_text;
  double m_posM;
  double m_timeSec;
};
template <typename SpeedAt>
vector<SaidPhrase> DriveRoute(NotificationManager & manager, vector<RouteTurn> const & route, double toM,
                              SpeedAt const & speedAt)
{
  vector<SaidPhrase> said;
  double t = 1000.0;
  for (double pos = 0.0; pos < toM; t += 1.0)
  {
    double const speed = speedAt(pos);
    manager.SetSpeedMetersPerSecond(speed);
    manager.SetNowForTesting(t);
    vector<TurnItemDist> turns;
    for (auto const & r : route)
      if (r.m_atM > pos)
        turns.emplace_back(r.m_turn, r.m_atM - pos);
    if (turns.empty())
      break;
    vector<string> out;
    manager.GenerateTurnNotifications(turns, out);
    for (auto const & o : out)
      said.push_back({o, pos, t});
    pos += speed;
  }
  return said;
}

NotificationManager ItalianPiMapsVoice()
{
  string itJson;
  TEST(GetJsonBuffer(platform::TextSource::TtsSound, "it", itJson), ());
  // The app's settings (see NotificationManager::NotificationManager).
  auto manager = NotificationManager::CreateNotificationManagerForTesting(
      8 /* startBeforeSeconds */, 35 /* minStartBeforeMeters */, 150 /* maxStartBeforeMeters */,
      170 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, itJson,
      30 /* notificationTimeSecond */, 13.6 /* speedMeterPerSecond */);
  manager.SetLocaleWithJsonForTesting(itJson, "it");
  manager.EnablePiMapsVoiceForTesting();
  return manager;
}

bool IsFiller(string const & text)
{
  return text.rfind("Prosegui", 0) == 0 || text.rfind("Tieni la", 0) == 0;
}

// The ramps of idx 412-451: 6 straights and 4 slight turns without names, then the left turn, at 49 km/h.
vector<RouteTurn> ExitRamps(bool withRouteSilences)
{
  using routing::turns::TurnItem;
  using routing::turns::VoiceSilence;
  auto straight = [](uint32_t idx) { return TurnItem(idx, CarDirection::GoStraight); };
  auto slight = [](uint32_t idx, CarDirection dir)
  {
    TurnItem t(idx, dir);
    t.m_betweenRamps = true;
    return t;
  };
  vector<RouteTurn> route = {{straight(412), 100.},
                             {slight(415, CarDirection::TurnSlightRight), 180.},
                             {straight(420), 260.},
                             {slight(425, CarDirection::TurnSlightRight), 330.},
                             {straight(430), 420.},
                             {slight(433, CarDirection::TurnSlightLeft), 500.},
                             {straight(438), 560.},
                             {slight(441, CarDirection::TurnSlightLeft), 640.},
                             {straight(445), 700.},
                             {straight(448), 760.},
                             {TurnItem(451, CarDirection::TurnLeft), 860.}};
  if (!withRouteSilences)
    return route;
  // What the route builder does: the straights onto unnamed ramps are not said, nor a "keep" side said again
  // less than 300 m later.
  routing::turns::sound::VoiceRoad const ramp{"", "", ftypes::HighwayClass::Motorway, true};
  vector<routing::turns::sound::KeepSideTurn> keep;
  for (auto & r : route)
  {
    if (routing::turns::sound::IsJunctionStraightSilent(r.m_turn.m_turn, ramp, false /* competingWay */))
      r.m_turn.m_voiceSilence = VoiceSilence::Junction;
    routing::turns::sound::KeepSideTurn k;
    k.m_side = r.m_turn.m_turn == CarDirection::TurnSlightRight  ? 1
               : r.m_turn.m_turn == CarDirection::TurnSlightLeft ? -1
                                                                 : 0;
    k.m_betweenRamps = r.m_turn.m_betweenRamps;
    k.m_silent = r.m_turn.m_voiceSilence != VoiceSilence::None;
    k.m_fromStartM = r.m_atM;
    keep.push_back(k);
  }
  for (size_t i : routing::turns::sound::KeepSidePhrasesToMute(keep))
    route[i].m_turn.m_voiceSilence = VoiceSilence::KeepSideRepeat;
  return route;
}

// The left turn at 860 m: its notice (~200 m) and its phrase at the turn, said in time.
void CheckLeftTurnInTime(vector<SaidPhrase> const & said)
{
  int notices = 0;
  int atTurn = 0;
  for (auto const & p : said)
  {
    double const toTurnM = 860.0 - p.m_posM;
    if (p.m_text.rfind("Tra ", 0) == 0 && p.m_text.find("gira a sinistra") != string::npos)
    {
      ++notices;
      TEST(toTurnM >= 150.0 && toTurnM <= 260.0, (p.m_text, toTurnM));
    }
    if (p.m_text == "Gira a sinistra.")
    {
      ++atTurn;
      TEST(toTurnM >= 60.0 && toTurnM <= 115.0, (p.m_text, toTurnM));
    }
    TEST(p.m_text.find("Poi prosegui") == string::npos && p.m_text.find("Poi tieni") == string::npos, (p.m_text));
  }
  TEST_EQUAL(notices, 1, ());
  TEST_EQUAL(atTurn, 1, ());
}
}  // namespace

UNIT_TEST(PiMapsJunctionRules)
{
  using routing::turns::TurnItem;
  using routing::turns::sound::IsJunctionStraightSilent;
  using routing::turns::sound::IsRealManeuver;
  using routing::turns::sound::KeepSideTurn;
  using routing::turns::sound::KeepSidePhrasesToMute;
  using routing::turns::sound::VoiceRoad;
  using ftypes::HighwayClass;

  // Straight onto a ramp or an unnamed road: not said; onto a named street or at a real fork: said.
  TEST(IsJunctionStraightSilent(CarDirection::GoStraight, {"", "", HighwayClass::Motorway, true}, false), ());
  TEST(IsJunctionStraightSilent(CarDirection::GoStraight, {"", "", HighwayClass::Secondary, false}, false), ());
  TEST(!IsJunctionStraightSilent(CarDirection::GoStraight, {"Seestrasse", "", HighwayClass::Secondary, false}, false),
       ());
  TEST(!IsJunctionStraightSilent(CarDirection::GoStraight, {"", "", HighwayClass::Motorway, true}, true), ());
  TEST(!IsJunctionStraightSilent(CarDirection::TurnSlightRight, {"", "", HighwayClass::Motorway, true}, false), ());

  // Real maneuvers and fillers.
  TEST(IsRealManeuver(TurnItem(1, CarDirection::TurnLeft)), ());
  TEST(IsRealManeuver(TurnItem(1, CarDirection::EnterRoundAbout)), ());
  TEST(IsRealManeuver(TurnItem(1, CarDirection::ExitHighwayToRight)), ());
  TEST(IsRealManeuver(TurnItem(1, CarDirection::ReachedYourDestination)), ());
  TurnItem keepExit(1, CarDirection::ExitHighwayToRight);
  keepExit.m_voiceKeepSide = true;
  TEST(!IsRealManeuver(keepExit), ());
  TEST(!IsRealManeuver(TurnItem(1, CarDirection::GoStraight)), ());
  TEST(!IsRealManeuver(TurnItem(1, CarDirection::TurnSlightLeft)), ());

  // "Keep right" between ramps 150 m after "keep right": muted; after "keep left", or 350 m later: said.
  auto keep = [](int side, double atM, bool betweenRamps = true)
  {
    KeepSideTurn k;
    k.m_side = side;
    k.m_betweenRamps = betweenRamps;
    k.m_fromStartM = atM;
    return k;
  };
  TEST_EQUAL(KeepSidePhrasesToMute({keep(1, 100.), keep(1, 250.)}), (vector<size_t>{1}), ());
  TEST_EQUAL(KeepSidePhrasesToMute({keep(1, 100.), keep(-1, 250.)}), (vector<size_t>{}), ());
  TEST_EQUAL(KeepSidePhrasesToMute({keep(1, 100.), keep(1, 450.)}), (vector<size_t>{}), ());
  // A muted one does not count; a fork that is not between ramps is not muted.
  TEST_EQUAL(KeepSidePhrasesToMute({keep(1, 100.), keep(1, 250.), keep(1, 420.)}), (vector<size_t>{1}), ());
  TEST_EQUAL(KeepSidePhrasesToMute({keep(1, 100.), keep(1, 250., false)}), (vector<size_t>{}), ());
}

// PiMaps (dev-44, 13:32: 11 phrases in 53 s, the left turn said only 15 m before it, the driver went straight): at
// most 2 filler phrases, the left turn with its notice at ~200 m and its phrase at the turn.
UNIT_TEST(PiMapsExitRampsNoBurst)
{
  auto manager = ItalianPiMapsVoice();
  auto const said = DriveRoute(manager, ExitRamps(true /* withRouteSilences */), 900.0, [](double) { return 13.6; });
  size_t fillers = 0;
  for (auto const & p : said)
    fillers += IsFiller(p.m_text) ? 1 : 0;
  TEST_LESS_OR_EQUAL(fillers, 2, (said.size()));
  CheckLeftTurnInTime(said);

  // Without the route builder's silences (every straight and slight said): the left turn still comes in time.
  auto manager2 = ItalianPiMapsVoice();
  auto const said2 = DriveRoute(manager2, ExitRamps(false), 900.0, [](double) { return 13.6; });
  CheckLeftTurnInTime(said2);
  // Fillers at least 8 s apart.
  double lastFillerSec = -100.0;
  for (auto const & p : said2)
  {
    if (!IsFiller(p.m_text))
      continue;
    TEST_GREATER_OR_EQUAL(p.m_timeSec - lastFillerSec, routing::turns::sound::kPhraseMinGapSec, (p.m_text));
    lastFillerSec = p.m_timeSec;
  }
}

// PiMaps: the 8 s pause never skips a real maneuver: "keep right", then 6 s later the notice of the left turn.
UNIT_TEST(PiMapsRealTurnNotSkippedByPause)
{
  auto manager = ItalianPiMapsVoice();
  vector<RouteTurn> const route = {{{5 /* idx */, CarDirection::TurnSlightRight}, 120.},
                                   {{9 /* idx */, CarDirection::TurnLeft}, 330.}};
  auto const said = DriveRoute(manager, route, 340.0, [](double) { return 13.6; });
  TEST_GREATER_OR_EQUAL(said.size(), 3, ());
  TEST_EQUAL(said[0].m_text, "Tieni la destra.", ());
  TEST(said[1].m_text.rfind("Tra ", 0) == 0 && said[1].m_text.find("gira a sinistra") != string::npos,
       (said[1].m_text));
  TEST_LESS(said[1].m_timeSec - said[0].m_timeSec, routing::turns::sound::kPhraseMinGapSec, ());
  TEST_EQUAL(said.back().m_text, "Gira a sinistra.", ());
}

// PiMaps: after an exit, a left turn 600 m later is said with the exit, then again at ~200 m and at the turn.
UNIT_TEST(PiMapsTurnAfterExit)
{
  auto manager = ItalianPiMapsVoice();
  routing::turns::TurnItem exit(7 /* idx */, CarDirection::ExitHighwayToRight);
  exit.m_fromMainRoad = true;
  vector<RouteTurn> const route = {{exit, 2500.}, {{12 /* idx */, CarDirection::TurnLeft}, 3100.}};
  auto const said = DriveRoute(manager, route, 3110.0, [](double pos) { return pos < 2500.0 ? 25.0 : 13.6; });
  vector<string> texts;
  for (auto const & p : said)
    texts.push_back(p.m_text);
  TEST(std::find(texts.begin(), texts.end(), "Prendi l'uscita a destra. Poi tra seicento metri gira a sinistra.") !=
           texts.end(),
       (texts));
  size_t left = 0;
  for (auto const & t : texts)
    left += t.find("gira a sinistra") != string::npos || t == "Gira a sinistra." ? 1 : 0;
  TEST_EQUAL(left, 3, (texts));
  TEST_EQUAL(texts.back(), "Gira a sinistra.", (texts));
}

// PiMaps (dev-44: "Prendi l'uscita" onto the motorway from a primary road): an entrance is "take the ramp".
UNIT_TEST(PiMapsMotorwayEntranceIsRamp)
{
  using routing::turns::sound::IsMainRoadEntrance;
  using routing::turns::sound::VoiceRoad;
  using ftypes::HighwayClass;
  VoiceRoad const link{"", "", HighwayClass::Motorway, true};
  VoiceRoad const a1{"", "A1", HighwayClass::Motorway, false};
  VoiceRoad const trunk{"", "8", HighwayClass::Trunk, false};
  VoiceRoad const primary{"Zürcherstrasse", "", HighwayClass::Primary, false};
  // Primary -> two ramps -> motorway: an entrance; to a trunk from a primary road too.
  TEST(IsMainRoadEntrance(HighwayClass::Primary, {link, link, a1}), ());
  TEST(IsMainRoadEntrance(HighwayClass::Secondary, {link, trunk}), ());
  // From a motorway or a trunk onto a ramp: an exit, wherever the ramp goes.
  TEST(!IsMainRoadEntrance(HighwayClass::Motorway, {link, a1}), ());
  TEST(!IsMainRoadEntrance(HighwayClass::Trunk, {link, a1}), ());
  // Ramp to a primary road, or the route ends on the ramp: not an entrance.
  TEST(!IsMainRoadEntrance(HighwayClass::Primary, {link, primary}), ());
  TEST(!IsMainRoadEntrance(HighwayClass::Primary, {link, link}), ());

  string itJson;
  TEST(GetJsonBuffer(platform::TextSource::TtsSound, "it", itJson), ());
  auto manager = NotificationManager::CreateNotificationManagerForTesting(
      8 /* startBeforeSeconds */, 35 /* minStartBeforeMeters */, 150 /* maxStartBeforeMeters */,
      170 /* minDistToSayNotificationMeters */, measurement_utils::Units::Metric, itJson,
      30 /* notificationTimeSecond */, 13.6 /* speedMeterPerSecond */);
  manager.SetLocaleWithJsonForTesting(itJson, "it");
  manager.EnablePiMapsVoiceForTesting();
  manager.SetNowForTesting(1000.0);
  routing::turns::TurnItem ramp(7 /* idx */, CarDirection::ExitHighwayToRight);
  ramp.m_voiceRamp = true;
  vector<TurnItemDist> turns = {{ramp, 100.}};
  vector<string> said;
  manager.GenerateTurnNotifications(turns, said);
  TEST_EQUAL(said, vector<string>{"Prendi la rampa a destra."}, ());

  manager.SetNowForTesting(1030.0);
  routing::turns::TurnItem rampLeft(9 /* idx */, CarDirection::ExitHighwayToLeft);
  rampLeft.m_voiceRamp = true;
  turns = {{rampLeft, 100.}};
  manager.GenerateTurnNotifications(turns, said);
  TEST_EQUAL(said, vector<string>{"Prendi la rampa a sinistra."}, ());

  // A locale without the ramp: the exit with its side.
  manager.SetLocaleWithJsonForTesting("{\"exit_right\":\"Take the exit on the right.\",\"exit\":\"Exit.\"}", "xx");
  manager.SetNowForTesting(1060.0);
  routing::turns::TurnItem ramp2(11 /* idx */, CarDirection::ExitHighwayToRight);
  ramp2.m_voiceRamp = true;
  turns = {{ramp2, 100.}};
  manager.GenerateTurnNotifications(turns, said);
  TEST_EQUAL(said, vector<string>{"Take the exit on the right."}, ());
}
}  // namespace turns_sound_test
