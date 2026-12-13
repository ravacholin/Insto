package com.example.speech

import com.example.phone.FakeHttp
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** «IA» on a dictation: Gemini first, Groq only when Gemini cannot answer; the text travels as data. */
class DictationRewriterTest {
  private fun gemini(text: String, finish: String = "STOP") = JSONObject().put("candidates", JSONArray().put(JSONObject()
    .put("finishReason", finish).put("content", JSONObject().put("parts", JSONArray()
      .put(JSONObject().put("text", "pensando").put("thought", true))
      .put(JSONObject().put("text", text)))))).toString()

  private fun groq(text: String) = JSONObject().put("choices", JSONArray().put(JSONObject().put("finish_reason", "stop")
    .put("message", JSONObject().put("role", "assistant").put("content", text)))).toString()

  @Test fun geminiAnswersAndGroqIsNotAsked() = runBlocking {
    val geminiHttp = FakeHttp.json(200, gemini("Mañana voy a la reunión."))
    val groqHttp = FakeHttp.json(200, groq("no"))
    val rewriter = DictationRewriter({ "g" }, { "q" }, geminiHttp, groqHttp)
    val outcome = rewriter.rewrite("eh mañana este voy a la reunión", "sacale las muletillas")
    assertEquals(DictationRewriter.Outcome.Done("Mañana voy a la reunión.", "Gemini"), outcome)
    assertEquals(1, geminiHttp.exchanges.size)
    assertTrue(groqHttp.exchanges.isEmpty())
    // The dictated text and the instruction travel as one quoted JSON, apart from the system instruction.
    val sent = JSONObject(geminiHttp.last.bodyText())
    assertFalse(sent.getJSONObject("systemInstruction").toString().contains("reunión"))
    val user = JSONObject(sent.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))
    assertEquals("eh mañana este voy a la reunión", user.getString("text"))
    assertEquals("sacale las muletillas", user.getString("instruction"))
  }

  @Test fun groqTakesOverWhenGeminiFails() = runBlocking {
    val geminiHttp = FakeHttp.json(503, "{}")
    val groqHttp = FakeHttp.json(200, groq("«Estimado: le escribo por la reunión.»"))
    val rewriter = DictationRewriter({ "g" }, { "q" }, geminiHttp, groqHttp)
    val outcome = rewriter.rewrite("che te escribo por lo de la reunión", "hacelo más formal")
    assertEquals(DictationRewriter.Outcome.Done("Estimado: le escribo por la reunión.", "Groq"), outcome)
    assertEquals("Bearer q", groqHttp.last.header("Authorization"))
  }

  @Test fun anUnfinishedGeminiAnswerIsNotUsed() = runBlocking {
    val groqHttp = FakeHttp.json(200, groq("Texto corregido."))
    val rewriter = DictationRewriter({ "g" }, { "q" }, FakeHttp.json(200, gemini("Texto cort", "MAX_TOKENS")), groqHttp)
    assertEquals(DictationRewriter.Outcome.Done("Texto corregido.", "Groq"), rewriter.rewrite("texto", "corregí"))
  }

  @Test fun bothFailingLeavesGeminisReason() = runBlocking {
    val rewriter = DictationRewriter({ "g" }, { null }, FakeHttp.json(429, "{}"), FakeHttp.json(200, groq("x")))
    val outcome = rewriter.rewrite("texto", "corregí") as DictationRewriter.Outcome.Failed
    assertTrue(outcome.message, outcome.message.startsWith("No se pudo trabajar el texto con IA. Gemini alcanzó su cuota"))
    assertFalse(outcome.message.contains("pedido"))
  }

  @Test fun withoutAGeminiKeyGroqsReasonIsSaid() = runBlocking {
    val rewriter = DictationRewriter({ null }, { "q" }, FakeHttp.json(200, gemini("x")), FakeHttp.json(401, "{}"))
    val outcome = rewriter.rewrite("texto", "corregí") as DictationRewriter.Outcome.Failed
    assertTrue(outcome.message, outcome.message.contains("Groq rechazó la clave"))
  }

  @Test fun emptyInputsNeverReachTheNetwork() = runBlocking {
    val geminiHttp = FakeHttp.json(200, gemini("x"))
    val rewriter = DictationRewriter({ "g" }, { "q" }, geminiHttp, geminiHttp)
    assertEquals(DictationRewriter.Outcome.Failed(DictationRewriter.EMPTY_INSTRUCTION), rewriter.rewrite("texto", "  "))
    assertEquals(DictationRewriter.Outcome.Failed(DictationRewriter.EMPTY_TEXT), rewriter.rewrite(" ", "corregí"))
    assertTrue(geminiHttp.exchanges.isEmpty())
  }
}
