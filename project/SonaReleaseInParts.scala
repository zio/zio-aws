import sbt.*
import sbt.Keys.*

/** Adds the `sonaReleaseInParts` command, which the release job of CI runs
  * instead of `sonaRelease`.
  *
  * The Central Portal accepts at most 1 GB per upload, see
  * https://central.sonatype.org/publish/publish-portal-upload/. One release of
  * zio-aws is more than 2 GB, so it's released as several deployments.
  */
object SonaReleaseInParts extends AutoPlugin {

  override val trigger = allRequirements

  // Jars are already compressed, so a bundle has about the size of its files. The rest is a margin.
  private val maxPartBytes = 900L * 1000 * 1000

  override lazy val globalSettings =
    Seq(commands ++= Seq(sonaReleaseInParts, stageSonaPart))

  /** Splits the staged modules into parts, then runs `sonaRelease` for each.
    */
  private lazy val sonaReleaseInParts =
    Command.command("sonaReleaseInParts") { state =>
      val staging = stagingDirectory(state)
      val modules =
        (staging / "dev" / "zio").listFiles().toList.sortBy(_.getName)
      val parts = split(modules.map(module => module -> sizeOf(module)))

      IO.delete(partsDirectory(state))
      parts.zipWithIndex.foreach { case (part, index) =>
        part.foreach { module =>
          IO.move(
            module,
            partsDirectory(
              state
            ) / index.toString / "dev" / "zio" / module.getName
          )
        }
      }

      state.log.info(
        s"releasing ${modules.size} modules in ${parts.size} deployments"
      )
      parts.indices.toList.flatMap(index =>
        List(s"stageSonaPart $index", "sonaRelease")
      ) ::: state
    }

  /** Makes one part the content of the directory that `sonaRelease` uploads. */
  private lazy val stageSonaPart =
    Command.single("stageSonaPart") { (state, index) =>
      IO.delete(stagingDirectory(state))
      IO.move(partsDirectory(state) / index, stagingDirectory(state))
      state
    }

  private def stagingDirectory(state: State): File =
    targetDirectory(state) / "sona-staging"

  private def partsDirectory(state: State): File =
    targetDirectory(state) / "sona-parts"

  private def targetDirectory(state: State): File =
    Project.extract(state).get(ThisBuild / baseDirectory) / "target"

  private def sizeOf(module: File): Long =
    module.allPaths.get.filter(_.isFile).map(_.length).sum

  /** Keeps the order of the modules, and starts a new part when the next module
    * doesn't fit into the current one.
    */
  private def split(modules: List[(File, Long)]): List[List[File]] = {
    val (parts, _) =
      modules.foldLeft((List.empty[List[File]], 0L)) {
        case ((current :: done, size), (module, moduleSize))
            if size + moduleSize <= maxPartBytes =>
          ((module :: current) :: done, size + moduleSize)
        case ((done, _), (module, moduleSize)) =>
          (List(module) :: done, moduleSize)
      }
    parts.map(_.reverse).reverse
  }
}
