package com.example.phone
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WorkflowStoreTest {
 @Test fun persistedInFlightStepIsRecoveredAsUncertain() {
  val app=ApplicationProvider.getApplicationContext<Application>()
  val store=WorkflowStore(app);store.write(null)
  try {
   val runner=WorkflowRunner(save=store::write)
   runner.prepare(listOf(PhoneCommand.Timer(60)));runner.confirm();runner.next()
   val recovered=WorkflowRunner(store.read(),store::write)
   assertEquals(StepStatus.UNCERTAIN,recovered.snapshot!!.steps.single().status)
   assertNull(recovered.next())
  }finally {store.write(null)}
 }

 @Test fun aFailedCommitKeepsTheLastAtomicStateAndACorruptFileNeverReplaysAnOlderStep() {
  val app = ApplicationProvider.getApplicationContext<Application>()
  val name = "workflow-commit-test.json"
  val file = java.io.File(app.noBackupFilesDir, name)
  val archived = DurableFiles.previousOf(file)
  val store = WorkflowStore(app, name)
  val other = WorkflowStore(app, name)
  val snapshot = WorkflowSnapshot(steps = listOf(WorkflowStep(PhoneCommand.Timer(60))), confirmed = true)
  val saved = DurableFiles.beforeCommit
  try {
   store.write(snapshot)
   archived.writeText(file.readText())
   DurableFiles.beforeCommit = { target -> if (target == file) throw java.io.IOException("cut") }
   val executing = snapshot.copy(steps = snapshot.steps.map { it.copy(status = StepStatus.EXECUTING) })
   assertThrows(java.io.IOException::class.java) { store.write(executing) }
   assertEquals(snapshot, other.read())
   DurableFiles.beforeCommit = saved
   store.write(executing)
   file.writeText("broken")
   assertThrows(IllegalStateException::class.java) { other.read() }
  } finally {
   DurableFiles.beforeCommit = saved
   store.write(null)
   archived.delete()
  }
 }

 @Test fun anEmptyStoreAndAnInterruptedLegacyAtomicWriteRemainReadable() {
  val app = ApplicationProvider.getApplicationContext<Application>()
  val name = "workflow-legacy-test.json"
  val file = java.io.File(app.noBackupFilesDir, name)
  val legacy = java.io.File(app.noBackupFilesDir, "$name.bak")
  val store = WorkflowStore(app, name)
  val snapshot = WorkflowSnapshot(steps = listOf(WorkflowStep(PhoneCommand.Timer(60), StepStatus.EXECUTING)))
  try {
   store.write(null)
   assertNull(store.read())
   store.write(snapshot)
   assertTrue(file.renameTo(legacy))
   assertEquals(snapshot, store.read())
   assertTrue(file.isFile)
   assertFalse(legacy.exists())
  } finally { store.write(null) }
 }
}
