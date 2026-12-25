package app.aaps.plus.calculator

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.coerceIn
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.nameStyle
import kotlinx.coroutines.delay

/** Who a value comes from: [USUAL] is gray, [READ] is AAPS's, [SET] is the user's, [CHANGED] is the user's and easily forgotten. */
internal enum class Standing { USUAL, READ, SET, CHANGED }

internal enum class Input { RESTING, TYPED, WRONG }

internal val quietInk: Color
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.colorScheme.onSurfaceVariant

/** Between Material's two outlines: a field at rest is told by its fill, form and place too. */
internal val quietEdge: Color
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.colorScheme.run { lerp(outlineVariant, outline, 0.35f) }

private val Input.color: Color?
    @Composable @ReadOnlyComposable get() = when (this) {
        Input.RESTING -> null
        Input.TYPED   -> MaterialTheme.colorScheme.primary
        Input.WRONG   -> MaterialTheme.colorScheme.error
    }

internal fun inputOf(typing: Typing?, wrong: Boolean, focused: Boolean = false): Input = when {
    wrong                     -> Input.WRONG
    typing != null || focused -> Input.TYPED
    else                      -> Input.RESTING
}

internal class FieldFocus {

    val requester = FocusRequester()
    var has by mutableStateOf(false)
}

@Composable
internal fun rememberFieldFocus() = remember { FieldFocus() }

/** Of [room] inside a card. The names need 92 dp and more with larger text, and more than 240 dp would tear − and + apart. */
internal fun stepperWidth(room: Dp, fontScale: Float): Dp = minOf(240.dp, room - maxOf(92.dp, 88.dp * fontScale)).coerceAtLeast(0.dp)

/** − and + with their gaps. */
internal val STEPS_WIDTH = 96.dp

/** False where the buttons would leave no room for the value. */
internal val LocalHasSteps = compositionLocalOf { true }

/** Of the field with the longest value it can have, so that none is cut and the buttons do not come and go while it changes. */
@Composable
internal fun widestField(field: TypedField, unit: String, decimals: Int = 0, style: TextStyle = nameStyle, words: String? = null, ask: String? = null): Dp {
    val digits = if (decimals == 0) "" else ".".padEnd(decimals + 1, '8')
    val number = when (field) {
        TypedField.CARBS, TypedField.PERCENTAGE -> "888"
        TypedField.CARB_TIME                    -> "${MINUS}88"
        TypedField.CORRECTION                   -> "${MINUS}88$digits"
        TypedField.DOSE                         -> "88$digits"
        TypedField.GLUCOSE                      -> if (decimals == 0) "888" else "88$digits"
    }
    val value = if (words == null) fieldWidth(number, unit, style) else fieldWidth("$words $number $unit", style = style)
    return if (ask == null) value else maxOf(value, fieldWidth(ask, style = style))
}

@Composable
internal fun fieldWidth(text: String, unit: String = "", style: TextStyle = nameStyle): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun width(text: String, style: TextStyle) = with(density) { measurer.measure(text, style.copy(fontWeight = FontWeight.Medium), softWrap = false, maxLines = 1).size.width.toDp() }
    // With the ends of the field and the cursor.
    return width(text, style) + (if (unit.isEmpty()) 0.dp else width(" $unit", labelStyle)) + 18.dp
}

/**
 * Whether a field and its buttons need more than [room]. In two columns by the [widest] value, as there is no room to change
 * while a number is typed. Else by the value of the moment, [now], and not back before the user has [left] the field.
 */
@Composable
internal fun needsOwnLine(room: Dp, widest: Dp, now: Dp, left: Boolean): Boolean {
    val before = remember { booleanArrayOf(false) }
    val needs = isBigText || room < (if (LocalSides.current == null) now else widest) + STEPS_WIDTH || before[0] && !left
    before[0] = needs
    return needs
}

/** Name left and [stepper] right, both on one baseline. With large text the stepper has a line of its own. */
@Composable
internal fun EnterLine(field: TypedField, name: String, input: Input, minHeight: Dp, widest: Dp, now: Dp, modifier: Modifier = Modifier, mark: (@Composable () -> Unit)? = null, helps: (@Composable RowScope.() -> Unit)?, stepper: @Composable (Modifier) -> Unit) = BoxWithConstraints(modifier.typedLine(field)) {
    val sides = LocalSides.current
    val typed = sides?.typed == field
    val under = sides?.takeIf { typed }?.under
    val room = maxWidth
    val wide = stepperWidth(room, LocalDensity.current.fontScale)
    val density = LocalDensity.current
    val big = needsOwnLine(wide, widest, now, left = input == Input.RESTING)
    LocalFieldInUse.current.KeepField(big) { it == field }
    // Beside the keyboard there is no room for a line of its own.
    val close = big && typed
    val label: @Composable (Modifier) -> Unit = {
        Text(name, style = if (input != Input.RESTING) nameStyle.copy(fontWeight = FontWeight.Medium) else nameStyle, color = input.color ?: Color.Unspecified, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = it)
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        if (big) {
            if (!close) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                label(Modifier.weight(1f))
                mark?.invoke()
            }
            val scale = if (close) minOf(density.fontScale, sides?.mostText ?: 1f) else density.fontScale
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale), LocalHasSteps provides (!big || !close && room >= widest + STEPS_WIDTH)) {
                Row(Modifier.fillMaxWidth().padding(bottom = if (close) 0.dp else 8.dp), Arrangement.spacedBy(if (close) 8.dp else 0.dp), Alignment.CenterVertically) {
                    if (close) label(Modifier.widthIn(max = (room - 8.dp - widest * (scale / density.fontScale)).coerceAtLeast(0.dp)))
                    stepper(Modifier.weight(1f))
                }
            }
        } else Box(Modifier.heightIn(min = minHeight), contentAlignment = Alignment.Center) {
            Row {
                label(Modifier.weight(1f).alignByBaseline())
                if (mark != null) Box(Modifier.align(Alignment.CenterVertically).padding(end = 4.dp)) { mark() }
                stepper(Modifier.width(wide).alignByBaseline())
            }
        }
        if (under != null) under() else if (helps != null) Row(
            (if (big) Modifier.fillMaxWidth() else Modifier.width(wide)).padding(bottom = if (big) 8.dp else if (minHeight < 56.dp) 0.dp else 4.dp),
            Arrangement.spacedBy(HomeGrid.gap),
            content = helps
        )
    }
}

/** − field +. */
@Composable
@Suppress("LongParameterList")
internal fun Stepper(
    field: TypedField,
    value: String,
    unit: String,
    name: String,
    spokenUnit: String,
    typing: Typing?,
    wrong: Boolean,
    standing: Standing,
    callbacks: CalculatorCallbacks,
    canLess: Boolean,
    canMore: Boolean,
    modifier: Modifier = Modifier,
    style: TextStyle = nameStyle,
    minHeight: Dp = 40.dp,
    decimals: Int = if (field == TypedField.CORRECTION || field == TypedField.DOSE) 2 else 0,
    focus: FieldFocus = rememberFieldFocus(),
    ask: String? = null,
    hasSteps: Boolean = true,
    spoken: String = if (ask != null) stringResource(R.string.calculator_a11y_enter, spokenUnit) else stringResource(R.string.calculator_a11y_field, name, typing.textOr(value), spokenUnit),
    before: String = "",
    words: Boolean = false
) = Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    val steps = hasSteps && LocalHasSteps.current
    if (steps) StepButton(Icons.Filled.Remove, stringResource(R.string.calculator_a11y_less, name), canLess) { callbacks.onStep(field, -1) }
    NumberField(
        field, value, unit, spoken, typing, wrong, standing, callbacks,
        Modifier.weight(1f), style, minHeight, decimals, focus, ask, before = before, words = words
    )
    if (steps) StepButton(Icons.Filled.Add, stringResource(R.string.calculator_a11y_more, name), canMore) { callbacks.onStep(field, 1) }
}

/**
 * Material's outlined field in its round form. What is typed is told at once, in [accept]'s form, so that a tap on the dose
 * never comes before the last digit. An empty field counts [value], which stands in it as its placeholder, or [ask] when there is
 * none. [mark] and [before] stand in front of the value. With [words] the unit is as large as the value.
 */
@Composable
@Suppress("LongParameterList")
internal fun NumberField(
    field: TypedField,
    value: String,
    unit: String,
    spoken: String,
    typing: Typing?,
    wrong: Boolean,
    standing: Standing,
    callbacks: CalculatorCallbacks,
    modifier: Modifier = Modifier,
    style: TextStyle = nameStyle,
    minHeight: Dp = 40.dp,
    decimals: Int = 0,
    focus: FieldFocus = rememberFieldFocus(),
    ask: String? = null,
    ink: Color? = null,
    mark: (@Composable () -> Unit)? = null,
    before: String = "",
    words: Boolean = false
) {
    val scheme = MaterialTheme.colorScheme
    val shown = typing?.text ?: value
    val inUse = LocalFieldInUse.current
    // Not saved by itself: the view model has the text, and one from before the phone was turned twice would come back.
    val text = remember { TextFieldState(shown) }
    // Which field the cursor was put back into. Until it is left, nothing else moves the cursor there.
    var returnedTo by remember { mutableStateOf(field.takeIf(inUse::returnsTo)) }
    var withoutKeyboard by remember { mutableStateOf(returnedTo != null && !inUse.keyboard) }
    var focused by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LifecycleResumeEffect(Unit) {
        if (focus.has && !focused) {
            withoutKeyboard = !inUse.keyboard
            focus.requester.requestFocus()
        }
        onPauseOrDispose { }
    }
    val input = inputOf(typing, wrong, focus.has)
    val changed = standing == Standing.CHANGED && input == Input.RESTING
    val number = when {
        wrong                                                -> scheme.error
        ink != null                                          -> ink
        changed                                              -> scheme.onPrimaryContainer
        standing == Standing.USUAL && input == Input.RESTING -> quietInk
        else                                                 -> scheme.onSurface
    }
    val weight = if (standing == Standing.SET || standing == Standing.CHANGED || input != Input.RESTING) FontWeight.Medium else FontWeight.Normal
    val here by rememberUpdatedState(field)
    val onType by rememberUpdatedState(callbacks.onType)
    val onLeave by rememberUpdatedState(callbacks.onLeave)
    val typed by rememberUpdatedState(callbacks.typed)
    // By the calculator, not by the user, whose selection has handles.
    var selected by remember { mutableStateOf(false) }
    var keys by remember { mutableIntStateOf(0) }

    // The field is the one source while it is typed in. Only what something else changed is written into it.
    LaunchedEffect(field, focus.has, typing == null, typing?.revision, if (typing?.edited != true) shown else null) {
        // This runs after the frame, and by then more can be typed than the frame has.
        val newest = typed(field)?.takeIf { it.edited }?.text
        if (newest == null && focus.has && typing?.edited == true) return@LaunchedEffect
        val wanted = newest ?: if (focus.has && typing == null && numberOf(shown) == 0.0) "" else shown
        if (text.text.toString() != wanted) {
            selected = focus.has
            text.write(wanted, select = focus.has)
        }
    }
    // Not when only the field changes: "Total dose" can take the place of a correction nobody is in.
    LaunchedEffect(focus.has) { if (!focus.has && !inUse.returnsTo(here)) onLeave(here) }
    LaunchedEffect(Unit) {
        if (returnedTo != null) {
            val selection = inUse.selection
            focus.requester.requestFocus()
            text.edit { this.selection = selection.coerceIn(0, length) }
        }
        snapshotFlow { text.selection }.collect {
            if (focus.has) inUse.selection = it
            if (it != TextRange(0, text.text.length)) selected = false
        }
    }
    LaunchedEffect(field, focus.has) {
        if (focus.has) inUse.onFocus(field, true)
        if (returnedTo == field) return@LaunchedEffect
        if (focus.has) {
            // The tap that gave the focus sets the cursor after it.
            val before = keys
            delay(SELECT_AFTER_MS)
            if (keys == before) {
                selected = true
                text.edit { selection = TextRange(0, length) }
            }
        } else text.edit { selection = TextRange(length) }
    }
    // Its handles would hide what stands under the field, and Compose cannot leave them out.
    val colors = LocalTextSelectionColors.current
    CompositionLocalProvider(LocalTextSelectionColors provides if (selected || text.selection.collapsed) TextSelectionColors(Color.Transparent, colors.backgroundColor) else colors) { BasicTextField(
        state = text,
        modifier = modifier
            .typedField(field)
            .minimumInteractiveComponentSize()
            .focusRequester(focus.requester)
            .onFocusChanged {
                focused = it.isFocused
                // A screen that is turned or left loses the focus too, but nobody left the field.
                if (focused || lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || !focus.has) {
                    if (focus.has && !focused) {
                        withoutKeyboard = false
                        returnedTo = null
                    }
                    focus.has = focused
                    inUse.onFocus(here, focused)
                }
            }
            .semantics { contentDescription = spoken },
        inputTransformation = remember(field, decimals) {
            InputTransformation {
                val before = originalText.toString()
                // Only the cursor has moved, by a key or the keyboard.
                if (asCharSequence().toString() == before) return@InputTransformation
                val accepted = accept(field, before, asCharSequence().toString())
                if (accepted == before) revertAllChanges()
                else {
                    if (accepted != asCharSequence().toString()) replace(0, length, accepted)
                    keys++
                    onType(field, accepted)
                }
            }
        },
        textStyle = style.copy(fontWeight = weight, color = number),
        keyboardOptions = KeyboardOptions(keyboardType = if (decimals == 0) KeyboardType.Number else KeyboardType.Decimal, imeAction = ImeAction.Done, showKeyboardOnFocus = !withoutKeyboard),
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(if (wrong) scheme.error else scheme.primary),
        decorator = { inner ->
            Box(contentAlignment = Alignment.Center, propagateMinConstraints = true) {
                Edge(if (changed) scheme.primaryContainer else scheme.surfaceContainerLowest, input, Modifier.matchParentSize())
                Box(Modifier.heightIn(min = minHeight).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    val empty = text.text.isEmpty()
                    val asks = ask != null && empty
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        mark?.invoke()
                        val unitStyle = (if (words) style else labelStyle).copy(fontWeight = weight)
                        val unitInk = if (changed || wrong) number else if (input == Input.TYPED) scheme.onSurface else quietInk
                        if (!asks && before.isNotEmpty()) Text("$before ", style = unitStyle, color = unitInk, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline().clearAndSetSemantics { })
                        Box((if (empty && !focus.has) Modifier.size(0.dp) else Modifier.width(IntrinsicSize.Min)).alignByBaseline()) { inner() }
                        if (empty) Text(ask ?: value, style = style, color = quietInk, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
                        if (!asks && unit.isNotEmpty()) Text(" $unit", style = unitStyle, color = unitInk, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline().clearAndSetSemantics { })
                    }
                }
            }
        }
    ) }
}

/** With [select] the next digit starts anew: after "+10" it would go on behind the new sum. */
private fun TextFieldState.write(value: String, select: Boolean) = edit {
    replace(0, length, value)
    selection = TextRange(if (select) 0 else length, length)
}

/** Whether a step leads back from a number that is refused, whatever counts instead of it. */
internal val Typing?.isRefused: Boolean get() = this?.limit != null

/** A refused number can only be stepped back towards the range. Where there is no number, no other one may take its place. */
internal val Typing?.canLess: Boolean get() = this?.limit == null || limit.kind in listOf(Limit.Kind.AT_MOST, Limit.Kind.NEAREST, Limit.Kind.DECIMALS)
internal val Typing?.canMore: Boolean get() = this?.limit == null || limit.kind in listOf(Limit.Kind.AT_LEAST, Limit.Kind.NEAREST, Limit.Kind.DECIMALS)

internal fun Typing?.textOr(placeholder: String): String = this?.text?.ifEmpty { null } ?: placeholder

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Edge(fill: Color, input: Input, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val ring = input.color
    OutlinedTextFieldDefaults.Container(
        enabled = true,
        isError = input == Input.WRONG,
        interactionSource = remember { MutableInteractionSource() },
        modifier = modifier,
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = fill, errorContainerColor = fill, unfocusedBorderColor = ring ?: quietEdge),
        shape = CircleShape,
        unfocusedBorderThickness = if (ring == null) 1.dp else 2.dp
    )
}

/** Goes on while it is held. */
@Composable
private fun StepButton(icon: ImageVector, spoken: String, enabled: Boolean, onStep: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val step by rememberUpdatedState(onStep)
    var repeated by remember { mutableStateOf(false) }
    LaunchedEffect(pressed && enabled) {
        if (pressed && enabled) {
            repeated = false
            delay(HOLD_MS)
            while (true) {
                repeated = true
                step()
                delay(REPEAT_MS)
            }
        }
    }
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        FilledTonalIconButton(
            onClick = { if (!repeated) onStep() },
            enabled = enabled,
            interactionSource = interactions,
            colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = scheme.surfaceContainerHighest, contentColor = scheme.primary, disabledContainerColor = scheme.surfaceContainerHigh)
        ) { Icon(icon, contentDescription = spoken, modifier = Modifier.size(24.dp)) }
    }
}

/** What helps with the value of the field above it. */
@Composable
internal fun HelpButton(text: String, spoken: String, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = scheme.surfaceContainerHighest, contentColor = scheme.primary, disabledContainerColor = scheme.surfaceContainerHigh),
        contentPadding = PaddingValues(horizontal = 4.dp),
        modifier = modifier
    ) {
        Row(Modifier.clearAndSetSemantics { contentDescription = spoken }, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, style = labelStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1, softWrap = false)
        }
    }
}

private const val SELECT_AFTER_MS = 50L
private const val HOLD_MS = 500L
private const val REPEAT_MS = 100L
