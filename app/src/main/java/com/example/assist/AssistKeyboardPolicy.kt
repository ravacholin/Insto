package com.example.assist

internal fun shouldAutoFocusAssistText(
  enabled: Boolean,
  firstCreation: Boolean,
  standardAssist: Boolean,
  screenInteractiveAtLaunch: Boolean,
  historyOnly: Boolean,
  launchedForProposal: Boolean,
  workflowActive: Boolean,
  showGeminiSetup: Boolean,
): Boolean = enabled && firstCreation && standardAssist && screenInteractiveAtLaunch && !historyOnly &&
  !launchedForProposal && !workflowActive && !showGeminiSetup
