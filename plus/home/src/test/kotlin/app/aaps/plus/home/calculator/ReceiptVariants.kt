package app.aaps.plus.home.calculator

/** The editors take a fitting entry of their own, so draw them with one state: `--states meal`. */
internal val receiptVariants: Map<String, CalculatorVariant> = buildMap {
    put("receipt", CalculatorVariant { state, callbacks -> Receipt(state, callbacks) })
    fun opened(name: String, state: (mmol: Boolean) -> CalculatorState) =
        put("receipt-$name", CalculatorVariant { given, callbacks -> Receipt(state(given.unit == app.aaps.plus.home.GlucoseUnitLabel.MMOL), callbacks) })

    val meal = Entry(carbs = 50)
    // Suggested 4.60 U, wanted 4.00 U.
    val suggested = Entry(carbs = 41)
    opened("time") { calculator(it, meal.copy(carbTime = 20, reminder = true, editor = CalculatorEditor.CARB_TIME)) }
    opened("meal-type") { calculator(it, meal.copy(meal = app.aaps.core.data.model.CarbsType.PIZZA, editor = CalculatorEditor.MEAL)) }
    opened("percentage") { calculator(it, meal.copy(percentage = 80, editor = CalculatorEditor.PERCENTAGE)) }
    opened("profile") { calculator(it, meal.copy(editor = CalculatorEditor.PROFILE)) }
    opened("notes") { calculator(it, meal.copy(notes = "Pizza at Luigi's", editor = CalculatorEditor.NOTES)) }
    opened("glucose") { mmol -> calculator(mmol, meal.copy(glucose = 155.0, typed = true, editor = CalculatorEditor.GLUCOSE, typing = Typing(TypedField.GLUCOSE, if (mmol) "8.6" else "155"))) }
    opened("suggested") { calculator(it, suggested) }
    opened("dose") { calculator(it, suggested.copy(correction = -0.6, editor = CalculatorEditor.DOSE, typing = Typing(TypedField.DOSE, "4"))) }
    opened("dose-set") { calculator(it, suggested.copy(correction = -0.6)) }
}
