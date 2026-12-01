package spy.tools

import spy.model.{IpLocation, LocationReceipt}

import java.util.Locale

/** The server side log line of a location report : everything received and worked out, on one line.
  *
  *   - the browser position is rounded to 2 decimals (about 1km) : enough to see the API at work, without keeping
  *     where people precisely are in the journal ;
  *   - the values sent by the browser are cleaned of control characters and truncated, a report can't forge log lines.
  */
object LocationLog {

  def coarse(d: Double): String = "%.2f".formatLocal(Locale.ROOT, d)

  def clean(value: String, max: Int = 64): String = {
    val printable = value.map(c => if (Character.isISOControl(c)) ' ' else c).trim
    if (printable.length > max) printable.take(max) + "…" else printable
  }

  private def opt(value: Option[Any], max: Int = 64): String = value.map(v => clean(v.toString, max)).getOrElse("-")

  private def list(values: Iterable[String], max: Int = 10): String =
    if (values.isEmpty) "-" else values.take(max).map(clean(_, 40)).mkString(",") + (if (values.size > max) ",…" else "")

  def place(location: IpLocation): String =
    clean(
      List(location.city, location.region, location.countryCode).flatten.mkString("/") +
        location.asOrganization.map(org => s" ($org${location.asNumber.map(n => s" AS$n").getOrElse("")})").getOrElse(""),
      120
    )

  def describe(receipt: LocationReceipt, userAgent: Option[String]): String = {
    val r        = receipt.report
    val position = for { lat <- r.latitude; lon <- r.longitude } yield s"${coarse(lat)},${coarse(lon)}"
    val fields   = List(
      "ip"             -> opt(receipt.clientIP),
      "ipLocation"     -> receipt.ipLocation.map(place).getOrElse("-"),
      "outcome"        -> opt(r.outcome, 20),
      "permission"     -> opt(r.permission, 20),
      "secure"         -> opt(r.secureContext),
      "policyAllows"   -> opt(r.policyAllows),
      "position~"      -> position.getOrElse("-"),
      "accuracy"       -> r.accuracyMeters.map(a => s"${a.round}m").getOrElse("-"),
      "ipDistance"     -> receipt.ipDistanceKm.map(d => s"${d}km").getOrElse("-"),
      "error"          -> opt(r.errorMessage, 100),
      "timeZone"       -> opt(r.timeZone),
      "utcOffset"      -> opt(r.utcOffsetMinutes),
      "tzCountries"    -> list(receipt.timeZoneCountries),
      "languages"      -> list(r.languages),
      "acceptLanguage" -> opt(receipt.acceptLanguage, 100),
      "locale"         -> opt(r.locale),
      "calendar"       -> opt(r.calendar, 20),
      "digits"         -> opt(r.numberingSystem, 20),
      "hourCycle"      -> opt(r.hourCycle, 10),
      "firstDay"       -> opt(r.firstDayOfWeek),
      "keyboard"       -> opt(r.keyboardLayout, 80),
      "voices"         -> list(r.voices, 20),
      "regionHints"    -> list(receipt.regionHints),
      "webrtc"         -> list(r.webrtcAddresses.flatMap(LocationAnalysis.webrtcAddress)),
      "webrtcLocated"  -> (if (receipt.webrtcLocations.isEmpty) "-" else receipt.webrtcLocations.map(l => s"${l.ip}=${place(l)}").mkString(" ; ")),
      "userAgent"      -> opt(userAgent, 200)
    )
    val warnings = if (receipt.warnings.isEmpty) "none" else receipt.warnings.map(clean(_, 300)).mkString(" | ")
    s"Location report : ${fields.map((k, v) => s"$k=[$v]").mkString(" ")} warnings(${receipt.warnings.size})=[$warnings]"
  }
}
