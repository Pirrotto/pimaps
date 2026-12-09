#pragma once

#include <memory>
#include <unordered_set>

namespace routing
{
class Segment;

/// PiMaps (alternative routes): segments the router weighs heavier during one calculation, so it looks for a
/// different way (the "penalty method"). Only the route choice (EdgeEstimator::Purpose::Weight) changes, never
/// the travel times (Purpose::ETA). Passed per call through RouterDelegate; nothing global or persistent.
using PenalisedSegments = std::shared_ptr<std::unordered_set<Segment> const>;
}  // namespace routing
