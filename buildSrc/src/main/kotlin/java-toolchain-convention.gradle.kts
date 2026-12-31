plugins.withType<JavaBasePlugin> {
  extensions.configure<JavaPluginExtension> {
    toolchain {
      languageVersion.set(JavaLanguageVersion.of(Config.JAVA_VERSION.majorVersion.toInt()))
    }
  }
}
