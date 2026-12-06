package com.example.phone
import org.junit.Assert.*
import org.junit.Test
class TemporaryModePolicyTest {
 @Test fun manualChangesAndOwnershipLossPreventRestoration() {
  val lease = ModeLease("one", ModeKind.MEDIA_VOLUME, 9, 2, 2000, true)
  assertTrue(TemporaryModePolicy.canRestore(lease, current = 2))
  assertFalse(TemporaryModePolicy.canRestore(lease, current = 5))
  assertFalse(TemporaryModePolicy.canRestore(lease.copy(owned = false), current = 2))
 }
 @Test fun expiredAndOverlappingModesAreExplicit() {
  val lease = ModeLease("one", ModeKind.SILENT, 1, 0, 2000, true)
  assertTrue(TemporaryModePolicy.expired(lease, 2000))
  assertFalse(TemporaryModePolicy.expired(lease, 1999))
 }
 @Test fun afterARebootAnUntouchedModeIsRestoredAndAManualChangeIsKept() {
  // «No molestar por una hora», then the phone restarts before it ends.
  val lease = ModeLease("dnd", ModeKind.DND, original = 1, applied = 2, expiresAt = 3_600_000, owned = true)
  val afterBoot = TemporaryModePolicy.afterRestart(lease)
  assertTrue(afterBoot.owned)
  assertEquals(TemporaryModePolicy.Expiry.RESTORE, TemporaryModePolicy.atExpiry(afterBoot, current = 2))
  assertEquals(TemporaryModePolicy.Expiry.KEEP_MANUAL, TemporaryModePolicy.atExpiry(afterBoot, current = 1))
  assertEquals(TemporaryModePolicy.Expiry.KEEP_MANUAL, TemporaryModePolicy.atExpiry(afterBoot, current = 4))
 }
 @Test fun aVoiceCorrectionMovesTheEndOfTheSameLease() {
  val now = 1_000_000L
  val previous = PhoneCommand.TemporaryMode(ModeKind.DND, 1800)
  val lease = ModeLease("one", ModeKind.DND, 1, 2, now + 1_500_000, true, exact = true)
  val ready = TemporaryModePolicy.edit(lease, "one", previous, previous.copy(seconds = 3600), now, maxVolume = 15)
  assertEquals(TemporaryModePolicy.Edit.Ready(lease.copy(expiresAt = now + 3_300_000)), ready)
  // Shorter, but still ahead.
  val shorter = TemporaryModePolicy.edit(lease, "one", previous, previous.copy(seconds = 600), now, 15) as TemporaryModePolicy.Edit.Ready
  assertEquals(now + 300_000, shorter.lease.expiresAt)
  assertEquals(lease.original, shorter.lease.original)
  assertEquals(lease.id, shorter.lease.id)
 }
 @Test fun aVoiceCorrectionOfMediaVolumeChangesItsLevelInPlace() {
  val now = 0L
  val previous = PhoneCommand.TemporaryMode(ModeKind.MEDIA_VOLUME, 3600, percent = 20)
  val lease = ModeLease("vol", ModeKind.MEDIA_VOLUME, original = 9, applied = 3, expiresAt = 3_000_000, owned = true)
  val ready = TemporaryModePolicy.edit(lease, "vol", previous, previous.copy(percent = 60), now, maxVolume = 15)
   as TemporaryModePolicy.Edit.Ready
  assertEquals(9, ready.lease.applied)
  assertEquals(9, ready.lease.original)
  assertEquals(3_000_000L, ready.lease.expiresAt)
 }
 @Test fun aVoiceCorrectionNeverTouchesAnotherOrAMissingLease() {
  val now = 0L
  val previous = PhoneCommand.TemporaryMode(ModeKind.SILENT, 1800)
  val corrected = previous.copy(seconds = 3600)
  val lease = ModeLease("one", ModeKind.SILENT, 2, 0, 1_900_000, true)
  fun rejected(edit: TemporaryModePolicy.Edit) = (edit as TemporaryModePolicy.Edit.Rejected).message
  assertEquals(TemporaryModePolicy.GONE, rejected(TemporaryModePolicy.edit(null, "one", previous, corrected, now, 15)))
  assertEquals(TemporaryModePolicy.GONE, rejected(TemporaryModePolicy.edit(lease, null, previous, corrected, now, 15)))
  assertEquals(TemporaryModePolicy.GONE, rejected(TemporaryModePolicy.edit(lease.copy(id = "two"), "one", previous, corrected, now, 15)))
  assertEquals(TemporaryModePolicy.GONE, rejected(TemporaryModePolicy.edit(lease.copy(kind = ModeKind.DND), "one", previous, corrected, now, 15)))
  assertEquals(TemporaryModePolicy.GONE, rejected(TemporaryModePolicy.edit(lease, "one", previous, corrected, 1_900_000, 15)))
  assertEquals(TemporaryModePolicy.MANUAL, rejected(TemporaryModePolicy.edit(lease.copy(owned = false), "one", previous, corrected, now, 15)))
  // The new end would already be past, or beyond 24 h.
  assertEquals(TemporaryModePolicy.OUT_OF_RANGE, rejected(TemporaryModePolicy.edit(lease, "one", previous, previous.copy(seconds = 60), 1_000_000, 15)))
  assertEquals(TemporaryModePolicy.OUT_OF_RANGE, rejected(TemporaryModePolicy.edit(lease, "one", previous, previous.copy(seconds = 86_400), now, 15)))
 }
}
