package com.example.speech

import com.example.phone.CapabilityHealthCommand
import com.example.phone.LocalIntentRegistry
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import com.example.phone.PlatformAction
import com.example.phone.StopwatchOp
import com.example.phone.VolumeOp
import com.example.speech.LocalTranscriptionPolicy.Decision.CONFIRM
import com.example.speech.LocalTranscriptionPolicy.Decision.EXECUTE
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class LocalTranscriptionPolicyTest {
  private val sure = WordConfidence.of(listOf(0.97, 0.92, 0.95))
  private val oneDoubtfulWord = WordConfidence.of(listOf(0.98, 0.97, 0.35, 0.96))
  private val murky = WordConfidence.of(listOf(0.45, 0.4, 0.5))

  @Test fun simpleClearCommandsRunWithoutExtraConfirmations() {
    for (command in listOf(PhoneCommand.Torch(true), PhoneCommand.Volume(VolumeOp.UP), PhoneCommand.Stopwatch(StopwatchOp.START),
      PhoneCommand.Timer(300), PhoneCommand.OpenApp("Spotify"), PhoneCommand.Volume(VolumeOp.SET, 30)))
      assertEquals(command.toString(), EXECUTE, LocalTranscriptionPolicy.decide(command, sure))
  }

  @Test fun aDoubtfulWordInAParameterAsksFirst() {
    for (command in listOf(PhoneCommand.Timer(300), PhoneCommand.Alarm(7, 30), PhoneCommand.OpenApp("Spotify"),
      PhoneCommand.Volume(VolumeOp.SET, 30), PhoneCommand.MusicSearch("los redondos")))
      assertEquals(command.toString(), CONFIRM, LocalTranscriptionPolicy.decide(command, oneDoubtfulWord))
    // A fixed command does not depend on that word.
    assertEquals(EXECUTE, LocalTranscriptionPolicy.decide(PhoneCommand.Torch(true), oneDoubtfulWord))
  }

  @Test fun aVeryUncertainRequestAsksEvenForAFixedCommand() {
    assertEquals(CONFIRM, LocalTranscriptionPolicy.decide(PhoneCommand.Torch(true), murky))
  }

  @Test fun sensitiveCommandsAlwaysAsk() {
    for (command in listOf(PhoneCommand.Dial("Juan"), PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Juan", content = "llego tarde"),
      PhoneCommand.Platform(PlatformAction.CALL_DIRECT, "Juan"), PhoneCommand.Platform(PlatformAction.FILE_DELETE, "foto"),
      PhoneCommand.Platform(PlatformAction.ROUTINE_RUN, "salir"), PhoneCommand.SavePlace("casa", "Corrientes 1234")))
      assertEquals(command.toString(), CONFIRM, LocalTranscriptionPolicy.decide(command, sure))
  }

  @Test fun noConfidenceAtAllAsksOnlyWhereAParameterCouldBeWrong() {
    assertEquals(CONFIRM, LocalTranscriptionPolicy.decide(PhoneCommand.Timer(60), WordConfidence.of(listOf(null, null))))
    assertEquals(EXECUTE, LocalTranscriptionPolicy.decide(PhoneCommand.Torch(false), null))
  }

  /**
   * The open-vocabulary pass has no diagnostic grammar any more: the health phrases are recognized from the text
   * alone, by the same registry the panel uses (MainViewModel.routeFloatingRequest).
   */
  @Test fun diagnosticPhrasesAreStillResolvedFromTextAlone() {
    for (command in CapabilityHealthCommand.entries) for (phrase in command.phrases) {
      val text = phrase.trim('¿', '?', '¡', '!').lowercase(Locale.ROOT)
      val route = LocalIntentRegistry.default.matchPhrase(PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalize(text)))
      assertNotNull("«$text» → ${command.name}", CapabilityHealthCommand.of((route as? PhoneRoute.Local)?.command))
    }
  }
}
