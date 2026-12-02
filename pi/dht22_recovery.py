"""Handle intermittent and sustained DHT22 read errors on a fixed power supply."""
import errno
import logging
import time


LOG = logging.getLogger(__name__)
RETRY_SECONDS = 3
OUTAGE_SECONDS = 30
MAX_QUIET_SECONDS = 60


class RecoveringDht22Reader:
    """Wrap the validated kernel read. Only the sensor thread calls this object."""

    def __init__(self, read, stop_event, monotonic=time.monotonic):
        self.read = read
        self.stop_event = stop_event
        self.monotonic = monotonic
        self.failed_since = None
        self.next_probe = 0.0
        self.quiet_seconds = 0

    def __call__(self):
        if self.monotonic() < self.next_probe:
            raise BlockingIOError(errno.EAGAIN, "Room sensor is resting before its next probe")

        for attempt in range(2):
            try:
                reading = self.read()
            except (OSError, ValueError) as error:
                # Missing optional hardware and permission errors need no extra reads.
                if isinstance(error, OSError) and error.errno not in (
                        errno.EIO, errno.EAGAIN, errno.ETIMEDOUT):
                    raise
                now = self.monotonic()
                if self.failed_since is None:
                    self.failed_since = now
                if now - self.failed_since >= OUTAGE_SECONDS:
                    if not self.quiet_seconds:
                        LOG.warning("DHT22 reads have failed for %.0f s; spacing out sensor probes (%s)",
                                    now - self.failed_since, error)
                    self.quiet_seconds = min(MAX_QUIET_SECONDS,
                                             max(OUTAGE_SECONDS, 2 * self.quiet_seconds))
                    self.next_probe = now + self.quiet_seconds
                    raise
                # A timeout already waited for a reply. Leave the line idle until
                # the regular poll. A damaged frame gets one fresh acquisition.
                if (getattr(error, "errno", None) == errno.ETIMEDOUT or attempt
                        or self.stop_event.wait(RETRY_SECONDS)):
                    raise
            else:
                if self.quiet_seconds:
                    LOG.warning("DHT22 readings resumed after %.0f s", self.monotonic() - self.failed_since)
                self.failed_since = None
                self.next_probe = 0.0
                self.quiet_seconds = 0
                return reading
