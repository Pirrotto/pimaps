#pragma once

#include "routing/pimaps_penalties.hpp"
#include "routing/routing_callbacks.hpp"

#include "base/cancellable.hpp"

#include <mutex>

namespace routing
{
class RouterDelegate
{
public:
  static auto constexpr kNoTimeout = std::numeric_limits<uint32_t>::max();

  RouterDelegate();

  /// Set routing progress. Waits current progress status from 0 to 100.
  void OnProgress(float progress) const;
  void OnPointCheck(ms::LatLon const & point) const;

  void SetProgressCallback(ProgressCallback const & progressCallback);
  void SetPointCheckCallback(PointCheckCallback const & pointCallback);

  void SetTimeout(uint32_t timeoutSec);

  base::Cancellable const & GetCancellable() const { return m_cancellable; }
  /// PiMaps (alternative routes): this calculation looks for another way, see PenalisedSegments.
  void SetPenalties(PenalisedSegments segments, double factor)
  {
    m_penalised = std::move(segments);
    m_penaltyFactor = factor;
  }
  PenalisedSegments const & GetPenalisedSegments() const { return m_penalised; }
  double GetPenaltyFactor() const { return m_penaltyFactor; }

  void Reset() { return m_cancellable.Reset(); }
  void Cancel() { return m_cancellable.Cancel(); }
  bool IsCancelled() const { return m_cancellable.IsCancelled(); }

private:
  ProgressCallback m_progressCallback;
  PointCheckCallback m_pointCallback;

  base::Cancellable m_cancellable;
  PenalisedSegments m_penalised;
  double m_penaltyFactor = 1.0;
};
}  //  namespace routing
