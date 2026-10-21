"""First-sync readiness for the Pi's systemd-timesyncd deployment.

The Pi has no RTC. A persisted timesync clock can advance boot time without a
fresh network synchronization, so scheduling waits for timesyncd's volatile
``/run/systemd/timesync/synchronized`` marker. The marker records a successful
sync during this boot; it does not require continuous network availability.

This guard assumes systemd-timesyncd on systemd Linux. Another time service must
provide an equivalent trusted marker or replace this check; ntpd/chronyd alone
will not satisfy it. Non-systemd and non-Linux development hosts are permitted.
See systemd-timesyncd.service(8) and systemd-time-wait-sync.service(8).
"""

from pathlib import Path
import sys


def system_clock_ready(platform_name=None, systemd_path="/run/systemd/system",
                       synchronized_path="/run/systemd/timesync/synchronized"):
    """Return whether this deployment has passed its first-sync boot guard.

    Explicit platform and paths allow deterministic tests without inspecting the
    host's clock, network, services, or any paths beyond the supplied markers.
    Unreadable marker paths fail closed on Linux.
    """
    if (sys.platform if platform_name is None else platform_name) != "linux":
        return True
    try:
        if not Path(systemd_path).is_dir():
            return True
        return Path(synchronized_path).is_file()
    except OSError:
        return False
