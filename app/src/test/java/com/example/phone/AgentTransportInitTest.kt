package com.example.phone

import java.io.File
import java.net.URLClassLoader
import org.junit.Assert.assertNotNull
import org.junit.Test

/** Whichever class is used first, there is a transport. Its own class loader: initialization happens once per process. */
class AgentTransportInitTest {
  @Test fun theSlackTransportMayBeTheFirstClassUsed() {
    val classpath = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).toURI().toURL() }
    URLClassLoader(classpath.toTypedArray(), ClassLoader.getSystemClassLoader().parent).use { fresh ->
      Class.forName("com.example.phone.SlackAgentTransport", true, fresh)
      val companion = Class.forName("com.example.phone.AgentTransport", true, fresh).getField("Companion").get(null)
      assertNotNull(companion.javaClass.getMethod("getCurrent").invoke(companion))
    }
  }
}
