package zio.aws.codegen.generator

import zio.aws.codegen.loader.ModuleId

/** Generates the text of the artifact list page. */
trait ArtifactListGenerator {
  this: HasConfig with GeneratorBase =>

  /** Returns the page text: the core module, the four HTTP client modules and
    * one line for each of `ids`, sorted by module name.
    */
  def doGenerateArtifactList(ids: Set[ModuleId]): String = {
    val prefix = s"""---
                    |id: artifacts
                    |title: Artifacts
                    |---
                    |
                    |# Published artifacts
                    |
                    |Every module of one release is published with the same version number, so use one version for all the `zio-aws-*` modules in your build. Find the latest version on [Maven Central](https://central.sonatype.com/search?q=dev.zio+zio-aws) and replace the `<version>` placeholder with it. The core module is always needed. Add one HTTP client module, and add one module for each AWS service that your code calls.
                    |
                    |## Core module
                    |
                    |```scala
                    |"dev.zio" %% "zio-aws-core" % "<version>"
                    |```
                    |
                    |## HTTP client modules:
                    |
                    |```scala
                    |"dev.zio" %% "zio-aws-akka-http" % "<version>"
                    |"dev.zio" %% "zio-aws-http4s" % "<version>"
                    |"dev.zio" %% "zio-aws-netty" % "<version>"
                    |"dev.zio" %% "zio-aws-crt-http" % "<version>"
                    |```
                    |
                    |## List of all the generated libraries:
                    |
                    |```scala
                    |""".stripMargin

    val clients = ids.toList
      .sortBy(_.moduleName)
      .map { id =>
        s""""dev.zio" %% "zio-aws-${id.moduleName}" % "<version>""""
      }
      .mkString("\n")

    val postfix = "\n```\n"

    prefix + clients + postfix
  }

}
