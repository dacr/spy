name         := "spy"
organization := "fr.janalyse"
description  := "I'm not what you might think"

licenses += "NON-AI-APACHE2" -> url(s"https://github.com/non-ai-licenses/non-ai-licenses/blob/main/NON-AI-APACHE2")

scalaVersion := "3.10.1"

scalacOptions := Seq("-unchecked", "-deprecation", "-encoding", "utf8", "-feature", "-release", "25")

lazy val versions = new {
  // client side dependencies
  val swaggerui = "5.35.0"
  val bootstrap = "5.3.8"
  val jquery    = "4.1.0"
  val awesome   = "7.3.0"

  // server side dependencies
  val pureConfig      = "0.17.11"
  val pekko             = "1.7.1"
  val pekkoHttp         = "1.4.2"
  val pekkoHttpJsoniter = "3.12.0"
  val jsoniter          = "2.43.0"
  val logback           = "1.6.7"
  val slf4j           = "2.0.20"
  val scalatest       = "3.2.20"
  val commonsio       = "2.22.0"
  val webjarsLocator  = "0.52"
  val tapir           = "1.14.1"
  val maxmindDb       = "4.2.0"
}

// client side dependencies
libraryDependencies ++= Seq(
  "org.webjars" % "swagger-ui"   % versions.swaggerui,
  "org.webjars" % "bootstrap"    % versions.bootstrap,
  "org.webjars" % "jquery"       % versions.jquery,
  "org.webjars" % "font-awesome" % versions.awesome
)

// server side dependencies
libraryDependencies ++= Seq(
  "com.github.pureconfig"       %% "pureconfig-core"         % versions.pureConfig,
  "com.maxmind.db"               % "maxmind-db"              % versions.maxmindDb,
  "com.github.plokhotnyuk.jsoniter-scala" %% "jsoniter-scala-core"   % versions.jsoniter,
  "com.github.plokhotnyuk.jsoniter-scala" %% "jsoniter-scala-macros" % versions.jsoniter % "compile-internal",
  "org.apache.pekko"            %% "pekko-actor-typed"       % versions.pekko,
  "org.apache.pekko"            %% "pekko-http"              % versions.pekkoHttp,
  "org.apache.pekko"            %% "pekko-http-caching"      % versions.pekkoHttp,
  "org.apache.pekko"            %% "pekko-stream"            % versions.pekko,
  "org.apache.pekko"            %% "pekko-slf4j"             % versions.pekko,
  "org.apache.pekko"            %% "pekko-testkit"           % versions.pekko     % Test,
  "org.apache.pekko"            %% "pekko-stream-testkit"    % versions.pekko     % Test,
  "org.apache.pekko"            %% "pekko-http-testkit"      % versions.pekkoHttp % Test,
  "com.github.pjfanning"        %% "pekko-http-jsoniter-scala" % versions.pekkoHttpJsoniter,
  "org.slf4j"                    % "slf4j-api"               % versions.slf4j,
  "ch.qos.logback"               % "logback-classic"         % versions.logback,
  "commons-io"                   % "commons-io"              % versions.commonsio,
  "com.softwaremill.sttp.tapir" %% "tapir-pekko-http-server" % versions.tapir,
  "com.softwaremill.sttp.tapir" %% "tapir-jsoniter-scala"    % versions.tapir,
  "com.softwaremill.sttp.tapir" %% "tapir-swagger-ui-bundle" % versions.tapir,

  "org.scalatest"         %% "scalatest"            % versions.scalatest % Test,
  "org.webjars"            % "webjars-locator"      % versions.webjarsLocator
)

Compile / mainClass    := Some("spy.Main")
packageBin / mainClass := Some("spy.Main")

Test / testOptions += {
  val rel = scalaVersion.value.split("[.]").take(2).mkString(".")
  Tests.Argument(
    "-oDF", // -oW to remove colors
    "-u",
    s"target/junitresults/scala-$rel/"
  )
}

enablePlugins(JavaServerAppPackaging)
enablePlugins(SbtTwirl)

homepage   := Some(url("https://github.com/dacr/spy"))
scmInfo    := Some(ScmInfo(url(s"https://github.com/dacr/spy.git"), s"git@github.com:dacr/spy.git"))
developers := List(
  Developer(
    id = "dacr",
    name = "David Crosson",
    email = "crosson.david@gmail.com",
    url = url("https://github.com/dacr")
  )
)

Universal / topLevelDirectory := None
Universal / packageName       := s"${name.value}"
