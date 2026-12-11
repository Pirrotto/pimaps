#include "followed_polyline.hpp"

#include "geometry/mercator.hpp"

#include <algorithm>
#include <limits>

namespace routing
{
using namespace std;
using Iter = routing::FollowedPolyline::Iter;

Iter FollowedPolyline::Begin() const
{
  ASSERT(IsValid(), ());
  return Iter(m_poly.Front(), 0);
}

Iter FollowedPolyline::End() const
{
  ASSERT(IsValid(), ());
  return Iter(m_poly.Back(), m_poly.GetSize() - 1);
}

Iter FollowedPolyline::GetIterToIndex(size_t index) const
{
  ASSERT(IsValid(), ());
  ASSERT_LESS(index, m_poly.GetSize(), ());

  return Iter(m_poly.GetPoint(index), index);
}

double FollowedPolyline::GetDistanceM(Iter const & it1, Iter const & it2) const
{
  ASSERT(IsValid(), ());
  ASSERT(it1.IsValid() && it2.IsValid(), ());
  ASSERT_LESS_OR_EQUAL(it1.m_ind, it2.m_ind, ());
  ASSERT_LESS(it1.m_ind, m_poly.GetSize(), ());
  ASSERT_LESS(it2.m_ind, m_poly.GetSize(), ());

  if (it1.m_ind == it2.m_ind)
    return mercator::DistanceOnEarth(it1.m_pt, it2.m_pt);

  return (mercator::DistanceOnEarth(it1.m_pt, m_poly.GetPoint(it1.m_ind + 1)) + m_segDistance[it2.m_ind - 1] -
          m_segDistance[it1.m_ind] + mercator::DistanceOnEarth(m_poly.GetPoint(it2.m_ind), it2.m_pt));
}

double FollowedPolyline::GetTotalDistanceMeters() const
{
  if (!IsValid())
  {
    ASSERT(IsValid(), ());
    return 0;
  }
  return m_segDistance.back();
}

double FollowedPolyline::GetDistanceFromStartMeters() const
{
  if (!IsValid() || !m_current.IsValid())
  {
    ASSERT(IsValid(), ());
    ASSERT(m_current.IsValid(), ());
    return 0;
  }

  return (m_current.m_ind > 0 ? m_segDistance[m_current.m_ind - 1] : 0.0) +
         mercator::DistanceOnEarth(m_current.m_pt, m_poly.GetPoint(m_current.m_ind));
}

double FollowedPolyline::GetDistanceToEndMeters() const
{
  return GetTotalDistanceMeters() - GetDistanceFromStartMeters();
}

void FollowedPolyline::Swap(FollowedPolyline & rhs)
{
  m_poly.Swap(rhs.m_poly);
  m_segDistance.swap(rhs.m_segDistance);
  m_segProj.swap(rhs.m_segProj);
  swap(m_current, rhs.m_current);
  swap(m_nextCheckpointIndex, rhs.m_nextCheckpointIndex);
}

void FollowedPolyline::Update()
{
  size_t n = m_poly.GetSize();
  ASSERT_GREATER(n, 1, ());
  --n;

  m_segDistance.clear();
  m_segDistance.reserve(n);
  m_segProj.clear();
  m_segProj.reserve(n);

  double dist = 0.0;
  for (size_t i = 0; i < n; ++i)
  {
    m2::PointD const & p1 = m_poly.GetPoint(i);
    m2::PointD const & p2 = m_poly.GetPoint(i + 1);

    dist += mercator::DistanceOnEarth(p1, p2);

    m_segDistance.emplace_back(dist);
    m_segProj.emplace_back(p1, p2);
  }

  m_current = Iter(m_poly.Front(), 0);
}

bool FollowedPolyline::IsFakeSegment(size_t index) const
{
  return binary_search(m_fakeSegmentIndexes.begin(), m_fakeSegmentIndexes.end(), index);
}

template <class DistanceFn>
Iter FollowedPolyline::GetBestProjection(m2::RectD const & posRect, DistanceFn const & distFn) const
{
  CHECK_EQUAL(m_segProj.size() + 1, m_poly.GetSize(), ());
  // At first trying to find a projection to two closest route segments of route which is close
  // enough to |posRect| center. If |m_current| is right before intermediate point we can get |closestIter|
  // right after intermediate point (in next subroute).
  size_t const hoppingBorderIdx = min(m_segProj.size(), m_current.m_ind + 2);
  Iter const closestIter = GetClosestProjectionInInterval(posRect, distFn, m_current.m_ind, hoppingBorderIdx);
  if (closestIter.IsValid())
    return closestIter;

  // If a projection to the two closest route segments is not found tries to find projection to other route
  // segments of current subroute.
  return GetClosestProjectionInInterval(posRect, distFn, hoppingBorderIdx, m_nextCheckpointIndex);
}

Iter FollowedPolyline::GetBestMatchingProjection(m2::RectD const & posRect) const
{
  CHECK_EQUAL(m_segProj.size() + 1, m_poly.GetSize(), ());
  // At first trying to find a projection to two closest route segments of route which is close
  // enough to |posRect| center. If |m_current| is right before intermediate point we can get |iter|
  // right after intermediate point (in next subroute).
  size_t const hoppingBorderIdx = min(m_nextCheckpointIndex, min(m_segProj.size(), m_current.m_ind + 3));
  auto const iter = GetClosestMatchingProjectionInInterval(posRect, m_current.m_ind, hoppingBorderIdx);
  if (iter.IsValid())
    return iter;
  // If a projection to the 3 closest route segments is not found tries to find projection to other route
  // segments of current subroute.
  return GetClosestMatchingProjectionInInterval(posRect, hoppingBorderIdx, m_nextCheckpointIndex);
}

bool FollowedPolyline::UpdateMatchingProjection(m2::RectD const & posRect)
{
  ASSERT(m_current.IsValid(), ());
  ASSERT_LESS(m_current.m_ind, m_poly.GetSize() - 1, ());

  auto const iter = GetBestMatchingProjection(posRect);

  if (iter.IsValid())
  {
    m_current = iter;
    return true;
  }

  return false;
}

bool FollowedPolyline::RewindMatchingProjection(m2::RectD const & posRect, double maxBackM)
{
  if (!m_current.IsValid() || m_segDistance.empty() || m_segProj.empty())
    return false;
  auto const distFromStart = [this](Iter const & it)
  {
    return (it.m_ind > 0 ? m_segDistance[it.m_ind - 1] : 0.0) +
           mercator::DistanceOnEarth(m_poly.GetPoint(it.m_ind), it.m_pt);
  };
  size_t const curIdx = std::min(m_current.m_ind, m_segProj.size() - 1);
  double const curDist = distFromStart(m_current);

  // PiMaps: the nearest match behind wins, searched in steps of 250 m. The closest point in the whole window
  // could be a part of the route that passes near itself further back (dev-35: moved back 1810 m after a
  // 446 m estimate).
  double constexpr kStepM = 250.0;
  Iter back;
  size_t hi = curIdx + 1;
  size_t fromIdx = curIdx;
  for (double limit = kStepM;; limit += kStepM)
  {
    double const l = std::min(limit, maxBackM);
    while (fromIdx > 0 && curDist - m_segDistance[fromIdx - 1] <= l)
      --fromIdx;
    if (fromIdx < hi)
    {
      back = GetClosestMatchingProjectionInInterval(posRect, fromIdx, hi);
      if (back.IsValid())
        break;
      hi = fromIdx;
    }
    if (l >= maxBackM || fromIdx == 0)
      break;
  }
  if (!back.IsValid())
    return false;

  double const backM = curDist - distFromStart(back);
  if (backM <= 0.0)
    return false;  // At or ahead of the current position: the normal matching takes it.
  // A match ahead that is nearer than the one behind: the car is ahead of the estimate, nothing to rewind.
  Iter const ahead = GetBestMatchingProjection(posRect);
  if (ahead.IsValid())
  {
    double const aheadM = distFromStart(ahead) - curDist;
    if (aheadM >= 0.0 && aheadM <= backM)
      return false;
  }
  m_current = back;
  return true;
}

bool FollowedPolyline::MatchNearestInRange(m2::PointD const & pt, double fromM, double toM, double maxDistM)
{
  if (!m_current.IsValid() || m_segDistance.empty() || m_segProj.empty())
    return false;
  Iter best;
  double bestDist = maxDistM;
  for (size_t i = 0; i < m_segProj.size(); ++i)
  {
    double const segStart = i > 0 ? m_segDistance[i - 1] : 0.0;
    if (m_segDistance[i] < fromM)
      continue;
    if (segStart > toM)
      break;
    m2::PointD const proj = m_segProj[i].ClosestPointTo(pt);
    double const along = segStart + mercator::DistanceOnEarth(m_poly.GetPoint(i), proj);
    if (along < fromM || along > toM)
      continue;
    double const d = mercator::DistanceOnEarth(proj, pt);
    if (d <= bestDist)
    {
      best = Iter(proj, i);
      bestDist = d;
    }
  }
  if (!best.IsValid())
    return false;
  m_current = best;
  return true;
}

double FollowedPolyline::GetDistanceFromStartMeters(Iter const & it) const
{
  if (!it.IsValid() || m_segDistance.empty() || it.m_ind >= m_poly.GetSize())
    return 0.0;
  return (it.m_ind > 0 ? m_segDistance[it.m_ind - 1] : 0.0) +
         mercator::DistanceOnEarth(m_poly.GetPoint(it.m_ind), it.m_pt);
}

Iter FollowedPolyline::UpdateProjection(m2::RectD const & posRect)
{
  ASSERT(m_current.IsValid(), ());
  ASSERT_LESS(m_current.m_ind, m_poly.GetSize() - 1, ());

  Iter res;
  m2::PointD const currPos = posRect.Center();
  res = GetBestProjection(posRect, [&](Iter const & it) { return mercator::DistanceOnEarth(it.m_pt, currPos); });

  if (res.IsValid())
    m_current = res;
  return res;
}

void FollowedPolyline::SetFakeSegmentIndexes(vector<size_t> && fakeSegmentIndexes)
{
  ASSERT(is_sorted(fakeSegmentIndexes.cbegin(), fakeSegmentIndexes.cend()), ());
  m_fakeSegmentIndexes = std::move(fakeSegmentIndexes);
}

double FollowedPolyline::GetDistFromCurPointToRoutePointMerc() const
{
  if (!m_current.IsValid())
    return 0.0;

  return m_poly.GetPoint(m_current.m_ind).Length(m_current.m_pt);
}

double FollowedPolyline::GetDistFromCurPointToRoutePointMeters() const
{
  if (!m_current.IsValid())
    return 0.0;

  return mercator::DistanceOnEarth(m_poly.GetPoint(m_current.m_ind), m_current.m_pt);
}

void FollowedPolyline::GetCurrentDirectionPoint(m2::PointD & pt, double toleranceM) const
{
  ASSERT(IsValid(), ());
  size_t currentIndex = min(m_current.m_ind + 1, m_poly.GetSize() - 1);
  m2::PointD point = m_poly.GetPoint(currentIndex);
  for (; currentIndex < m_poly.GetSize() - 1; point = m_poly.GetPoint(++currentIndex))
    if (mercator::DistanceOnEarth(point, m_current.m_pt) > toleranceM)
      break;

  pt = point;
}

Iter FollowedPolyline::GetClosestMatchingProjectionInInterval(m2::RectD const & posRect, size_t startIdx,
                                                              size_t endIdx) const
{
  CHECK_LESS_OR_EQUAL(endIdx, m_segProj.size(), ());
  CHECK_LESS_OR_EQUAL(startIdx, endIdx, ());

  Iter nearestIter;
  double minDist = std::numeric_limits<double>::max();

  m2::PointD const currPos = posRect.Center();

  for (size_t i = startIdx; i < endIdx; ++i)
  {
    m2::PointD const pt = m_segProj[i].ClosestPointTo(currPos);

    if (!posRect.IsPointInside(pt))
      continue;

    double const dp = mercator::DistanceOnEarth(pt, currPos);
    if (dp >= minDist)
      continue;

    nearestIter = Iter(pt, i);
    minDist = dp;
  }

  return nearestIter;
}

std::vector<m2::PointD> FollowedPolyline::ExtractSubPolyline(double maxDistanceM) const
{
  std::vector<m2::PointD> result;
  if (!IsValid())
    return result;

  result.push_back(m_current.m_pt);

  size_t nextSegmentIdx = m_current.m_ind + 1;
  m2::PointD prev = m_current.m_pt;
  double remaining = maxDistanceM;
  size_t const maxSegmentIdx = m_poly.GetSize() - 1;

  while (nextSegmentIdx <= maxSegmentIdx && remaining > 0)
  {
    m2::PointD const & next = m_poly.GetPoint(nextSegmentIdx);
    remaining -= mercator::DistanceOnEarth(prev, next);
    prev = next;
    ++nextSegmentIdx;
    result.push_back(next);
  }

  return result;
}
}  //  namespace routing
