import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration
import java.util.Base64

import sbt.*
import sbt.Keys.*
import sbt.internal.sona.{PublishingType, SonaClient}
import sbt.librarymanagement.ivy.Credentials

import scala.util.{Failure, Success, Try}

/** Adds the `sonaReleaseInParts` command, which the release job of CI runs
  * instead of `sonaRelease`.
  *
  * The Central Portal accepts at most 1 GB per upload, and one release of
  * zio-aws is more than 2 GB. So it's uploaded as several deployments. They are
  * published only when the Portal has validated all of them.
  */
object SonaReleaseInParts extends AutoPlugin {

  override val trigger = allRequirements

  // Jars are already compressed, so a bundle has about the size of its files. The rest is a margin.
  private val maxPartBytes = 900L * 1000 * 1000

  private val userAgent = "zio-aws-release (+https://github.com/zio/zio-aws)"

  override lazy val globalSettings = Seq(commands += sonaReleaseInParts)

  private lazy val sonaReleaseInParts =
    Command.command("sonaReleaseInParts") { state =>
      val extracted = Project.extract(state)
      val log = state.log
      val name = extracted.get(sonaDeploymentName)
      val staging = extracted.get(Global / stagingDirectory)
      val bundles = makeBundles(staging)
      if (bundles.isEmpty) sys.error(s"nothing to release in $staging")

      val (newState, allCredentials) = extracted.runTask(credentials, state)
      val credential =
        Credentials
          .forHost(allCredentials, SonaClient.host)
          .getOrElse(sys.error(s"no credentials for ${SonaClient.host}"))
      val client = SonaClient.oauthClient(
        credential.userName,
        credential.passwd,
        extracted.get(sonaUploadRequestTimeout),
        userAgent
      )
      try {
        val deployments =
          bundles.zipWithIndex.map { case (bundle, index) =>
            val partName = s"$name:part-${index + 1}-of-${bundles.size}"
            val id = client.uploadBundle(
              bundle.toPath,
              partName,
              PublishingType.UserManaged,
              log
            )
            log.info(s"$partName is deployment $id")
            id -> partName
          }
        // Fails here if a part isn't valid. Nothing is public yet.
        deployments.foreach { case (id, partName) =>
          client.waitForDeploy(id, partName, PublishingType.UserManaged, 1, log)
        }
        val notPublished = deployments.filterNot { case (id, _) =>
          publish(id, credential, log)
        }
        if (notPublished.nonEmpty)
          sys.error(
            s"publish these deployments by hand in the Central Portal: ${notPublished.mkString(", ")}"
          )
        deployments.foreach { case (id, partName) =>
          client.waitForDeploy(id, partName, PublishingType.Automatic, 1, log)
        }
      } finally client.close()
      newState
    }

  /** Zips the staged files into bundles of at most `maxPartBytes`. The files of
    * a module stay together.
    */
  private def makeBundles(staging: File): List[File] = {
    // Maven Central doesn't need the checksums of signatures. They are a third of all files.
    val files =
      staging.allPaths.get
        .filter(_.isFile)
        .filterNot(_.getName.matches(".*\\.asc\\.(md5|sha1)"))
    val modules = files
      .groupBy(_.getParentFile)
      .toList
      .sortBy(_._1.getPath)
      .map(_._2.toList)

    split(modules).zipWithIndex.map { case (part, index) =>
      val bundle =
        staging.getParentFile / "sona-bundle" / s"part-${index + 1}.zip"
      IO.zip(
        part.map(file => file -> IO.relativize(staging, file).get),
        bundle,
        Some(0L)
      )
      bundle
    }
  }

  private def split(modules: List[List[File]]): List[List[File]] = {
    val (parts, _) =
      modules.foldLeft((List.empty[List[File]], 0L)) {
        case ((parts, size), module) =>
          val moduleSize = module.map(_.length).sum
          parts match {
            case current :: done if size + moduleSize <= maxPartBytes =>
              ((current ::: module) :: done, size + moduleSize)
            case done => (module :: done, moduleSize)
          }
      }
    parts.reverse
  }

  /** Returns `false` instead of failing, so that one refused request doesn't
    * stop the other parts.
    * https://central.sonatype.org/publish/publish-portal-api/#publish-or-drop-the-deployment
    */
  private def publish(
      id: String,
      credential: DirectCredentials,
      log: Logger
  ): Boolean = {
    val token = Base64.getEncoder.encodeToString(
      s"${credential.userName}:${credential.passwd}".getBytes("UTF-8")
    )
    val request =
      HttpRequest
        .newBuilder(
          URI.create(s"${SonaClient.baseUrl}/publisher/deployment/$id")
        )
        .header("Authorization", s"Bearer $token")
        .header("User-Agent", userAgent)
        .timeout(Duration.ofMinutes(2))
        .POST(HttpRequest.BodyPublishers.noBody())
        .build()
    Try(
      HttpClient
        .newHttpClient()
        .send(request, HttpResponse.BodyHandlers.ofString())
    ) match {
      case Success(response) if response.statusCode == 204 => true
      case Success(response)                               =>
        log.error(
          s"publishing $id failed: ${response.statusCode} ${response.body}"
        )
        false
      case Failure(error) =>
        log.error(s"publishing $id failed: $error")
        false
    }
  }
}
