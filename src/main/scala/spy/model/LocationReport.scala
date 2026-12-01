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
  webrtcAddresses: List[String] = Nil
)

/** The server's answer : what it received, together with what it sees by itself. */
case class LocationReceipt(
  receivedOn: String,
  clientIP: Option[String],
  report: LocationReport
)
