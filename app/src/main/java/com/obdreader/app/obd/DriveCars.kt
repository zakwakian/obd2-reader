package com.obdreader.app.obd

/**
 * Which car each drive in Drive history was in, for the row of cars at its top. A drive saved since
 * 2.5.26 keeps the car's id and name ([TripSummary.carId], [TripSummary.car]); older ones have neither.
 *
 * A drive belongs to a car on the phone's list ([CarProfiles]) when it has that car's id, or failing
 * that the same name (a drive saved before the car had an id). A drive whose car has since been
 * removed keeps its own name, so it still has a place of its own in the row.
 */
object DriveCars {

    /** One car in the row: [key] picks its drives, [title] names it on a drive, [chip] on its button. */
    data class Car(val key: String, val title: String, val chip: String)

    /** The car [trip] was in, as a key for [filter]: null for a drive saved before cars were kept. */
    fun keyOf(trip: TripSummary, garage: CarProfiles.Garage): String? {
        trip.carId?.let { id -> if (garage.cars.any { it.id == id }) return "id:$id" }
        trip.car?.let { name -> garage.cars.firstOrNull { it.car?.label == name }?.let { return "id:${it.id}" } }
        return trip.car?.let { "car:$it" }
    }

    /** How [trip]'s car is named: its nickname on the phone when it has one, else the name the drive kept. */
    fun titleOf(trip: TripSummary, garage: CarProfiles.Garage): String? {
        val key = keyOf(trip, garage) ?: return null
        return garage.cars.firstOrNull { "id:${it.id}" == key }?.title ?: trip.car
    }

    /**
     * The cars [trips] were in, the one driven most recently first. Each button says the car's
     * nickname, else its make and model, with the year only where two cars would read the same.
     */
    fun cars(trips: List<TripSummary>, garage: CarProfiles.Garage): List<Car> {
        val seen = LinkedHashMap<String, String>()
        trips.sortedByDescending { it.startedAt }.forEach { t ->
            val key = keyOf(t, garage) ?: return@forEach
            if (key !in seen) seen[key] = titleOf(t, garage) ?: return@forEach
        }
        fun short(key: String, title: String): String {
            val profile = garage.cars.firstOrNull { "id:${it.id}" == key }
            if (profile?.nickname != null) return title
            return title.replace(Regex("^(19|20)\\d\\d "), "")
        }
        val shorts = seen.map { (key, title) -> key to short(key, title) }
        return seen.map { (key, title) ->
            val s = short(key, title)
            Car(key, title, if (shorts.count { it.second == s } > 1) title else s)
        }
    }

    /** Only the drives in car [key]; every drive when [key] is null (All cars). */
    fun filter(trips: List<TripSummary>, key: String?, garage: CarProfiles.Garage): List<TripSummary> =
        if (key == null) trips else trips.filter { keyOf(it, garage) == key }

    /**
     * The car (id and name) a drive is saved under when it ends: the one that was chosen when it began
     * ([id], [name]), even if another has been chosen since, with its name as it is now. A drive that
     * began before any car was chosen goes under the one chosen by the end. Nulls when there's none.
     */
    fun atEnd(id: String?, name: String?, garage: CarProfiles.Garage): Pair<String?, String?> {
        val label = if (id == null) garage.current?.car?.label else garage.cars.firstOrNull { it.id == id }?.car?.label ?: name
        return if (label == null) null to null else (id ?: garage.active) to label
    }

    /** Whether the row of cars is worth showing: the drives cover two cars or more. */
    fun showRow(cars: List<Car>): Boolean = cars.size >= 2

    /** The car Drive history opens on: the one chosen now, when it has drives; else All cars (null). */
    fun opening(cars: List<Car>, garage: CarProfiles.Garage): String? =
        garage.active?.let { "id:$it" }?.takeIf { key -> cars.any { it.key == key } }

    /**
     * The car to name on a drive's summary and share card. A drive saved before cars were kept names
     * the car on the phone only while there's just one, since it can only have been that one.
     */
    fun forSummary(trip: TripSummary, garage: CarProfiles.Garage, carNow: String?): String? =
        titleOf(trip, garage) ?: carNow?.takeIf { trip.car == null && garage.cars.size <= 1 }

    /** The car's name for a share card: the make and model it was saved with, never a nickname. */
    fun forCard(trip: TripSummary, garage: CarProfiles.Garage, carNow: String?): String? =
        trip.car ?: carNow?.takeIf { garage.cars.size <= 1 }
}
