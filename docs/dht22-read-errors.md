# DHT22 read errors

On controllers with a DHT22 room sensor, the API normally samples every five
seconds. After an I/O or frame-validation error it can try one more acquisition
three seconds later. Each timeout waits until the next regular poll. Only a
validated temperature and humidity pair updates the last reading and its age.
The sensor thread handles the wait, so price scheduling and manual commands
can continue.

After 30 seconds of continuous read failures, the Pi leaves the data line
idle for at least 30 seconds. If the next probe fails, it waits at least
60 seconds between probes. A valid sample restores the normal cadence.
The following commands show when a sustained outage began, when readings
resumed and which errors the kernel reported.

```sh
journalctl -b -u raspberry-ac-api --grep=DHT22 --no-pager
journalctl -b -k --grep=dht11 -n 10 --no-pager
```

Repeated `Only 0 signal edges detected` indicates that the kernel saw no reply.
The sensor receives continuous 3.3 V on physical pin 17. If it stays silent
through the quiet intervals, a power reset still requires shutting down the
Pi and disconnecting its supply. A loose lead also needs physical attention.

The AM2302 specifies at least two seconds between acquisitions.
[AM2302 technical manual, pages 5â€“6](https://www.aosong.com/uploadfiles/2025/04/20250417105409216.pdf#page=5)
