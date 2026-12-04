package com.example.assist

internal fun shouldAutoFocusAssistText(
  enabled: Boolean,
  firstCreation: Boolean,
  standardAssist: Boolean,
  screenInteractiveAtLaunch: Boolean,
  historyOnly: Boolean,
  carMode: Boolean,
  launchedForProposal: Boolean,
  workflowActive: Boolean,
  showGeminiSetup: Boolean,
): Boolean = enabled && firstCreation && standardAssist && screenInteractiveAtLaunch && !historyOnly && !carMode &&
  !launchedForProposal && !workflowActive && !showGeminiSetup
