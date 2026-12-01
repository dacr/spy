package spy.tools

import com.maxmind.db.Reader
import org.slf4j.LoggerFactory
import spy.model.IpLocation

import java.io.File
import java.net.InetAddress
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try}

/** Where an IP address is, from MaxMind DB format databases : DB-IP City Lite and ASN Lite are the expected ones
  * (CC-BY-4.0, packaged by nixpkgs as dbip-city-lite and dbip-asn-lite). Without databases, nothing is located.
  */
case class IpGeolocator(cityDatabase: Option[String], asnDatabase: Option[String]) {
  private val logger = LoggerFactory.getLogger(getClass)

  private def open(path: Option[String]): Option[Reader] =
    path.map(_.trim).filter(_.nonEmpty).flatMap { p =>
      Try(new Reader(new File(p))) match {
        case Success(reader) =>
          val meta = reader.getMetadata
          logger.info(s"IP geolocation database ${meta.databaseType} built on ${meta.buildTime} loaded from $p")
          Some(reader)
        case Failure(err)    =>
          logger.warn(s"IP geolocation database $p ignored : ${err.getMessage}")
          None
      }
    }

  private val city = open(cityDatabase)
  private val asn  = open(asnDatabase)

  /** The databases used, for attribution */
  val source: Option[String] =
    Option(List(city, asn).flatten.map { r =>
      val meta = r.getMetadata
      s"${meta.databaseType.replaceAll("""\s*\(compat=.*\)""", "")} ${meta.buildTime.toString.take(7)}"
    })
      .filter(_.nonEmpty)
      .map(_.mkString(", "))

  /** Only IP literals are accepted, never a host name : no DNS resolution may happen here */
  def address(ip: String): Option[InetAddress] =
    Try(InetAddress.ofLiteral(ip.trim.stripPrefix("[").stripSuffix("]"))).toOption

  private type Record = java.util.Map[?, ?]

  private def lookup(reader: Option[Reader], address: InetAddress): Option[Record] =
    reader.flatMap(r => Try(Option(r.get(address, classOf[java.util.Map[?, ?]]))).toOption.flatten)

  private def at(record: Record, path: String*): Option[Any] =
    path.foldLeft(Option[Any](record)) {
      case (Some(m: java.util.Map[?, ?]), key) => Option(m.get(key))
      case _                                   => None
    }

  private def name(record: Record, path: String*): Option[String] =
    at(record, (path :+ "names" :+ "en")*).map(_.toString)

  private def double(value: Option[Any]): Option[Double] = value.collect { case n: Number => n.doubleValue }

  def locate(ip: String): Option[IpLocation] =
    if (city.isEmpty && asn.isEmpty) None
    else
      address(ip).flatMap { address =>
        val c = lookup(city, address)
        val a = lookup(asn, address)
        Option.when(c.isDefined || a.isDefined) {
          IpLocation(
            ip = address.getHostAddress,
            countryCode = c.flatMap(at(_, "country", "iso_code")).map(_.toString),
            country = c.flatMap(name(_, "country")),
            continent = c.flatMap(name(_, "continent")),
            region = c.flatMap(at(_, "subdivisions")).collect { case l: java.util.List[?] => l.asScala.toList }.flatMap {
              _.collectFirst { case m: java.util.Map[?, ?] => name(m) }.flatten
            },
            city = c.flatMap(name(_, "city")),
            latitude = double(c.flatMap(at(_, "location", "latitude"))),
            longitude = double(c.flatMap(at(_, "location", "longitude"))),
            asNumber = a.flatMap(at(_, "autonomous_system_number")).collect { case n: Number => n.longValue },
            asOrganization = a.flatMap(at(_, "autonomous_system_organization")).map(_.toString)
          )
        }
      }
}
