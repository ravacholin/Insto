package com.example.assist

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareUriPolicyTest {
  private val pkg = "com.aistudio.pingassist.qvrtkm"

  @Test fun anotherAppsContentUriPasses() {
    assertTrue(ShareUriPolicy.allowed("content", "com.google.android.apps.photos.contentprovider", pkg))
    assertTrue(ShareUriPolicy.allowed("CONTENT", "media", pkg))
  }

  @Test fun insto_sOwnAuthoritiesNeverPass() {
    assertFalse(ShareUriPolicy.allowed("content", "$pkg.fileprovider", pkg))
    assertFalse(ShareUriPolicy.allowed("content", "$pkg.androidx-startup", pkg))
    assertFalse(ShareUriPolicy.allowed("content", pkg, pkg))
    assertFalse(ShareUriPolicy.allowed("content", "10@$pkg.fileprovider", pkg))
    assertFalse(ShareUriPolicy.allowed("content", "COM.AISTUDIO.PINGASSIST.QVRTKM.FILEPROVIDER", pkg))
    assertFalse(ShareUriPolicy.allowed("content", "insto.legacy", pkg, listOf("insto.legacy")))
  }

  @Test fun otherSchemesAndMissingAuthoritiesNeverPass() {
    assertFalse(ShareUriPolicy.allowed("file", "", pkg))
    assertFalse(ShareUriPolicy.allowed("file", null, pkg))
    assertFalse(ShareUriPolicy.allowed("https", "example.com", pkg))
    assertFalse(ShareUriPolicy.allowed(null, "media", pkg))
    assertFalse(ShareUriPolicy.allowed("content", null, pkg))
    assertFalse(ShareUriPolicy.allowed("content", " ", pkg))
  }

  @Test fun aSimilarButForeignPackageStillPasses() {
    assertTrue(ShareUriPolicy.allowed("content", "${pkg}x.provider", pkg))
  }
}
