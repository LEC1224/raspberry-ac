# Acknowledgments and third-party references

Raspberry AC's original source and enclosure design are covered by [LICENSE](LICENSE).
The references below retain their own licenses. No upstream firmware, PCB source,
Raspberry Pi OS image, Android SDK, or Python package is included in the release
archives.

## Toshiba infrared protocol

The independently written Python implementation in `pi/toshiba.py` uses protocol
facts documented by [IRremoteESP8266](https://github.com/crankyoldgit/IRremoteESP8266),
especially [ir_Toshiba.cpp](https://github.com/crankyoldgit/IRremoteESP8266/blob/master/src/ir_Toshiba.cpp)
and [ir_Toshiba.h](https://github.com/crankyoldgit/IRremoteESP8266/blob/master/src/ir_Toshiba.h),
and checks them against recorded WH-TG01NE commands. Credit to David Conran and the
IRremoteESP8266 contributors. Their C++ library is licensed under
[LGPL 2.1](https://github.com/crankyoldgit/IRremoteESP8266/blob/master/LICENSE.txt);
it is neither bundled nor linked into Raspberry AC.

## Enclosure reference dimensions

The enclosure uses dimensions from the
[Raspberry Pi 3 B+ mechanical drawing](https://datasheets.raspberrypi.com/rpi3/raspberry-pi-3-b-plus-mechanical-drawing.pdf)
and [Adafruit's Infrared IR Remote Transceiver PCB](https://github.com/adafruit/Adafruit-Infrared-IR-Remote-Transceiver).
The Adafruit board was designed by Limor Fried/Ladyada for Adafruit Industries
and is available under
[Creative Commons Attribution-ShareAlike 3.0](https://github.com/adafruit/Adafruit-Infrared-IR-Remote-Transceiver/blob/main/license.txt).
The enclosure contains simplified clearance envelopes and mounting dimensions;
Adafruit's PCB, schematic and product photographs are not redistributed here.

## Electricity prices and system tools

Prices are fetched from [Elprisetjustnu](https://www.elprisetjustnu.se/elpris-api),
which publishes Swedish spot prices sourced from ENTSO-E. Credit to the service
and its underlying data providers. The code license does not grant rights to
third-party price data or guarantee the service's continued availability.

Raspberry Pi OS, Linux IR tools (`ir-ctl`/v4l-utils), Avahi, Python, Android and
optional CAD/build tools are installed separately under their upstream licenses.
Raspberry Pi, Android, Toshiba and Adafruit names identify compatibility; this is
an independent community project.
