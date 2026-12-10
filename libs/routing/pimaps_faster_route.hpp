#pragma once

#include "routing/segment.hpp"

#include <algorithm>
#include <chrono>
#include <unordered_map>
#include <utility>
#include <vector>

namespace routing
{
/// PiMaps (A4): decides whether a faster route found while driving is worth a question. Only a real gain counts
/// (at least 3 min and 8% of the time left) on a way that really differs (500 m or more). A way the driver said
/// no to (or let the question expire on) is not offered again for 10 min, unless its gain grew by 3 more minutes.
/// No clock of its own and no routing: the session gives it the numbers, the tests too.
class FasterRouteDecider
{
public:
  using Clock = std::chrono::steady_clock;

  static double constexpr kMinGainSec = 3 * 60;
  static double constexpr kMinGainShare = 0.08;
  static double constexpr kMinDifferentM = 500;
  static double constexpr kSameWayShare = 0.8;
  static double constexpr kRegainSec = 3 * 60;
  static auto constexpr kDeclineMemory = std::chrono::minutes(10);

  struct Candidate
  {
    double m_gainSec = 0.0;
    /// Time left on the current route, with its traffic now.
    double m_remainingSec = 0.0;
    /// Length of the candidate that is not on the current route.
    double m_differentM = 0.0;
    /// The candidate's segments with their lengths, to recognise the same way later.
    std::vector<std::pair<Segment, double>> m_segments;
  };

  static double MinGainSec(double remainingSec) { return std::max(kMinGainSec, kMinGainShare * remainingSec); }

  bool ShouldOffer(Candidate const & c, Clock::time_point now) const
  {
    if (c.m_gainSec < MinGainSec(c.m_remainingSec) || c.m_differentM < kMinDifferentM)
      return false;
    for (auto const & d : m_declined)
    {
      if (now - d.m_at > kDeclineMemory)
        continue;
      if (SharedShare(c, d) >= kSameWayShare && c.m_gainSec < d.m_gainSec + kRegainSec)
        return false;
    }
    return true;
  }

  void Declined(Candidate const & c, Clock::time_point now)
  {
    m_declined.erase(std::remove_if(m_declined.begin(), m_declined.end(),
                                    [now](DeclinedWay const & d) { return now - d.m_at > kDeclineMemory; }),
                     m_declined.end());
    DeclinedWay d;
    d.m_gainSec = c.m_gainSec;
    d.m_at = now;
    for (auto const & [segment, length] : c.m_segments)
      d.m_segments.emplace(segment, length);
    m_declined.push_back(std::move(d));
  }

  void Reset() { m_declined.clear(); }

private:
  struct DeclinedWay
  {
    std::unordered_map<Segment, double> m_segments;
    double m_gainSec = 0.0;
    Clock::time_point m_at;
  };

  /// Share of the candidate's length on the declined way's segments.
  static double SharedShare(Candidate const & c, DeclinedWay const & d)
  {
    double total = 0.0;
    double shared = 0.0;
    for (auto const & [segment, length] : c.m_segments)
    {
      total += length;
      if (d.m_segments.count(segment) != 0)
        shared += length;
    }
    return total > 0.0 ? shared / total : 0.0;
  }

  std::vector<DeclinedWay> m_declined;
};
}  // namespace routing
