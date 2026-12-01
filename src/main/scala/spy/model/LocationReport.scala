package spy.model

/** What the /locate page learnt in the browser, sent back to the server.
  *
  * @param permission
  *   geolocation permission state before any request : granted, prompt, denied or unsupported
  * @param secureContext
  *   window.isSecureContext, the Geolocation API is only exposed to secure contexts
  * @param policyAllows
  *   whether the Permissions-Policy of the page allows geolocation (Chromium only)
  * @param outcome
  *   passive (no position asked), position, denied, unavailable, timeout or unsupported
  * @param webrtcAddresses
  *   addresses revealed by WebRTC ICE candidates (local, mDNS or public through STUN)
  */
case class LocationReport(
  permission: Option[String] = None,
  secureContext: Option[Boolean] = None,
  policyAllows: Option[Boolean] = None,
  outcome: Option[String] = None,
  latitude: Option[Double] = None,
  longitude: Option[Double] = None,
  accuracyMeters: Option[Double] = None,
  altitude: Option[Double] = None,
  altitudeAccuracyMeters: Option[Double] = None,
  heading: Option[Double] = None,
  speed: Option[Double] = None,
  positionTimestamp: Option[Long] = None,
  errorMessage: Option[String] = None,
  timeZone: Option[String] = None,
  utcOffsetMinutes: Option[Int] = None,
  languages: List[String] = Nil,
  locale: Option[String] = None,
  calendar: Option[String] = None,
  numberingSystem: Option[String] = None,
  hourCycle: Option[String] = None,
  firstDayOfWeek: Option[Int] = None,
  keyboardLayout: Option[String] = None,
  voices: List[String] = Nil,
  webrtcAddresses: List[String] = Nil
)

/** Where an IP address is, according to the IP geolocation databases */
case class IpLocation(
  ip: String,
  countryCode: Option[String] = None,
  country: Option[String] = None,
  continent: Option[String] = None,
  region: Option[String] = None,
  city: Option[String] = None,
  latitude: Option[Double] = None,
  longitude: Option[Double] = None,
  asNumber: Option[Long] = None,
  asOrganization: Option[String] = None
)

/** The server's answer : what it received, together with what it sees by itself.
  *
  * @param acceptLanguage
  *   the Accept-Language header, sent by the browser with every request
  * @param regionHints
  *   country codes found in the language settings of the user (navigator, formatting locale, Accept-Language),
  *   in that order. Voices are left out : installing a language pack doesn't mean living there.
  * @param timeZoneCountries
  *   the countries using the reported time zone
  * @param ipLocation
  *   where the IP address of the request is
  * @param webrtcLocations
  *   where the public addresses revealed by WebRTC are
  * @param ipDistanceKm
  *   distance between the position given by the browser and the IP location
  * @param warnings
  *   inconsistencies between all of this : VPN, proxy, traveller...
  * @param geolocationSource
  *   the IP geolocation databases used
  */
case class LocationReceipt(
  receivedOn: String,
  clientIP: Option[String],
  acceptLanguage: Option[String],
  regionHints: List[String],
  report: LocationReport,
  timeZoneCountries: List[String] = Nil,
  ipLocation: Option[IpLocation] = None,
  webrtcLocations: List[IpLocation] = Nil,
  ipDistanceKm: Option[Long] = None,
  warnings: List[String] = Nil,
  geolocationSource: Option[String] = None
)

object LocationReceipt {
  // language[-script][-REGION]... : the region is 2 letters or 3 digits (UN M.49, 419 is Latin America)
  private val regionSubtag = """^[a-zA-Z]{2,3}(?:[-_][a-zA-Z]{4})?[-_]([a-zA-Z]{2}|\d{3})(?:[-_].*)?$""".r

  def regionOf(tag: String): Option[String] = tag.trim match {
    case regionSubtag(region) => Some(region.toUpperCase)
    case _                    => None
  }

  /** Language tags of an Accept-Language header, its q weights dropped */
  def acceptLanguageTags(header: String): List[String] =
    header.split(",").toList.map(_.split(";").head.trim).filter(_.nonEmpty)

  def regionHints(report: LocationReport, acceptLanguage: Option[String]): List[String] = {
    val tags = report.languages ++ report.locale ++ acceptLanguage.toList.flatMap(acceptLanguageTags)
    tags.flatMap(regionOf).distinct
  }
}
