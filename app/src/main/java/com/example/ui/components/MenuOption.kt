package com.example.ui.components

/**
 * One option of a row's menu (1.64.0), drawn by whoever opens it: the panel's [androidx.compose.material3.DropdownMenu]
 * or Inicio's own sheet. [danger] marks the destructive one (Inicio paints it in Signal).
 */
internal data class MenuOption(
  val label: String,
  val enabled: Boolean = true,
  val danger: Boolean = false,
  val tag: String? = null,
  val onClick: () -> Unit,
)
