package spy.tools

import spy.model.{IpLocation, LocationReport}

/** Cross checks what a page learnt about its visitor : the inconsistencies give VPNs, proxies and travellers away. */
object LocationAnalysis {

  /** Great circle distance (haversine) in kilometers */
  def distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double = {
    val dLat = math.toRadians(lat2 - lat1)
    val dLon = math.toRadians(lon2 - lon1)
    val a    = math.pow(math.sin(dLat / 2), 2) + math.cos(math.toRadians(lat1)) * math.cos(math.toRadians(lat2)) * math.pow(math.sin(dLon / 2), 2)
    6371.0 * 2 * math.atan2(math.sqrt(a), math.sqrt(1 - a))
  }

  /** The address of a reported WebRTC candidate ("address kind..."), mDNS names hiding local addresses left out */
  def webrtcAddress(entry: String): Option[String] =
    entry.trim.split("\\s+").headOption.filter(_.nonEmpty).filterNot(_.endsWith(".local"))

  def label(location: IpLocation): String = {
    val place = List(location.city, location.country.orElse(location.countryCode)).flatten.mkString(", ")
    val where = if (place.isEmpty) location.ip else place
    location.asOrganization.map(org => s"$where, $org").getOrElse(where)
  }

  // Positions further apart than this are not explained by the IP geolocation imprecision
  val distanceWarningKm = 300

  /** Distance between the browser position and the IP location */
  def ipDistanceKm(report: LocationReport, ipLocation: Option[IpLocation]): Option[Long] =
    for {
      lat   <- report.latitude
      lon   <- report.longitude
      ip    <- ipLocation
      ipLat <- ip.latitude
      ipLon <- ip.longitude
    } yield distanceKm(lat, lon, ipLat, ipLon).round

  def warnings(
    report: LocationReport,
    regionHints: List[String],
    timeZoneCountries: Set[String],
    ipLocation: Option[IpLocation],
    webrtcLocations: List[IpLocation],
    ipDistance: Option[Long]
  ): List[String] = {
    val ipCountry = ipLocation.flatMap(_.countryCode)

    val timeZone = for {
      country <- ipCountry
      zone    <- report.timeZone
      if timeZoneCountries.nonEmpty && !timeZoneCountries.contains(country)
    } yield s"Your time zone $zone is the one of ${timeZoneCountries.toList.sorted.mkString(", ")}, " +
      s"but your IP address is located in ${ipLocation.flatMap(_.country).getOrElse(country)} : VPN, proxy or travelling ?"

    val languages = for {
      country <- ipCountry
      if regionHints.nonEmpty && !regionHints.contains(country)
    } yield s"None of your language settings (${regionHints.mkString(", ")}) points to " +
      s"${ipLocation.flatMap(_.country).getOrElse(country)}, where your IP address is located"

    // A dual stack connection shows an IPv4 and an IPv6 address of the same network : only another network
    // or another country reveals a VPN or a proxy bypassed by WebRTC
    val webrtc = for {
      ip    <- ipLocation.toList
      other <- webrtcLocations
      if other.ip != ip.ip
      if other.asNumber != ip.asNumber || other.countryCode != ip.countryCode
    } yield s"WebRTC reveals the public address ${other.ip} (${label(other)}), not the one your request came from " +
      s"(${label(ip)}) : your browser bypasses a VPN or a proxy"

    val distance = ipDistance.filter(_ > distanceWarningKm).map { km =>
      s"Your IP address places you about $km km away from the position given by your browser"
    }

    timeZone.toList ++ languages ++ webrtc ++ distance
  }
}
