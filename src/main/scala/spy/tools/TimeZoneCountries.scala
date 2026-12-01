package spy.tools

import scala.io.Source
import scala.util.Using

/** The countries using each IANA time zone, from the tzdata zone.tab (one country per zone, the country specific
  * names browsers often report) and zone1970.tab (all the countries sharing a zone). Both are public domain.
  */
object TimeZoneCountries {
  private def load(resource: String): List[(String, Set[String])] =
    Using(Source.fromResource(resource, getClass.getClassLoader)) { source =>
      source.getLines().filterNot(_.startsWith("#")).map(_.split("\t")).collect {
        case Array(countries, _, zone, _*) => zone -> countries.split(",").map(_.trim).toSet
      }.toList
    }.getOrElse(Nil)

  val byZone: Map[String, Set[String]] =
    (load("spy/zone.tab") ++ load("spy/zone1970.tab")).groupMapReduce(_._1)(_._2)(_ ++ _)

  def countries(zone: String): Set[String] = byZone.getOrElse(zone.trim, Set.empty)
}
