HASS Gestalt
============

<a href="https://play.google.com/store/apps/details?id=io.bimmergestalt.hassgestalt"><img height="60" alt="Get it on Google Play" src="https://play.google.com/intl/en_us/badges/static/images/badges/en_badge_web_generic.png"/></a>

Years ago, there used to be an official Samsung Smartthings app for BMW/Mini NBT IDrive 4-6.
Though that app has since died, this project, in combination with [BimmerGestalt AAIdrive](https://github.com/BimmerGestalt/AAIdrive), reimplements the same convenient control over Home Assistant.
Check on your house while you are out and about: View sensor status and remotely toggle smartlocks or lights, all while sitting in traffic!

![Screenshot](docs/dashboard.jpg)

Server Access
-------------

This project needs to connect to your Home Assistant instance somehow, either through Nabu Casa's [Remote UI](https://www.nabucasa.com/config/remote/),
direct port forwarding, or through a VPN. With some custom authentication gateway setups, the important things are:

  - The `/auth/authorize` page must be accessible from a web browser on your phone, which means it is able to support extra authentication challenges such as 2FA or Social Auth.
  - The `/auth/token` OAuth Endpoint must be accessible directly
  - The `/api/websocket` API must be accessible directly  (The Login button in the phone interface appears after verifying this API is reachable)
  - To publish vehicle data, the app also needs access to `/api/mobile_app/registrations` and `/api/webhook/`.

Vehicle sensors
---------------

When AAIdrive connects to the car, HASS Gestalt adds the available sensors to its device under **Settings → Devices & services → Mobile App**. The Mobile App integration is enabled by default. Each phone installation represents one car and keeps its existing **Kilometerstand** entity. Changed readings are sent in batches about every five seconds while connected.

* **Driving** includes odometer, actual speed, engine RPM, engine and oil temperatures, and outside temperature.
* **Fuel and battery** includes tank contents, fuel range, overall range, electric range, 12 V battery level and traction battery charge where available. For hybrids reporting electric range, fuel range is the overall range less the electric range.
* **Trip** includes distance and elapsed minutes since the first odometer reading of this connection. The app estimates average consumption after the first kilometre when it has observed the fuel counter continuously from the start. Both average speed and fuel consumption memories from the on-board computer follow the car's own reset settings.
* **Instantaneous fuel consumption** is estimated in L/h, and in L/100 km at speeds of 5 km/h or more. BMW exposes a wrapping injection counter with an undocumented scale. The estimate starts at 1 µL per tick and adjusts after a continuous measured fuel drop of at least 5 L within the connection. A gap in counter readings makes the rate unavailable. [Counter observations](https://github.com/MGD4096/Gauge-App-for-NBTEvo-and-EntryNav2#readme)
* **Position** uses the vehicle GPS for the Home Assistant device tracker and the navigation system's town name when supplied. Select **Enable vehicle location** in the phone app and grant AAIdrive's personal car data permission. The tracker uses an estimated accuracy radius of 50 m because the position message contains coordinates only. The last reported position remains on the map between drives.

Privacy
-------

The app sends vehicle readings and, with permission, the vehicle location to the Home Assistant server you signed in to. It stores the Home Assistant login and the app registration on your phone. The project does not operate a telemetry or crash reporting service.
