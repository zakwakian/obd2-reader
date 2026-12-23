package com.obdreader.app.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import com.obdreader.app.obd.CodeStatus
import com.obdreader.app.obd.DtcLibrary
import com.obdreader.app.session.ObdSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Trouble codes in the car. The app is read-only, so codes are only ever read, never cleared.
 */
class CodesScreen(carContext: CarContext) : Screen(carContext) {

    private val carTiles = CarTiles(carContext)

    /** The code on the phone's plate for your style (or the simple plate if drawing it fails). */
    private fun plate(code: String, stored: Boolean) = try { carTiles.plate(code, stored) } catch (e: Exception) { CarLivery.plate(carContext, code, stored) }

    private var loading = false
    private var error: String? = null

    init {
        read(firstTime = true)
    }

    private fun read(firstTime: Boolean = false) {
        loading = true
        error = null
        if (!firstTime) invalidate() // the first draw already shows the loading state
        lifecycleScope.launch {
            try {
                ObdSession.readCodes()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Couldn't read codes"
            }
            loading = false
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val builder = ListTemplate.Builder()
            .setTitle("Trouble codes")
            .setHeaderAction(Action.BACK)
            .setActionStrip(
                ActionStrip.Builder()
                    .addAction(Action.Builder().setTitle("Read again").setOnClickListener { read() }.build())
                    .build(),
            )

        if (loading) return builder.setLoading(true).build()

        val list = ItemList.Builder()
        val codes = ObdSession.state.value.codes
        when {
            error != null -> list.setNoItemsMessage("Couldn't read codes: $error")
            codes == null -> list.setNoItemsMessage("The codes haven't been read yet")
            codes.total == 0 -> list.setNoItemsMessage(codes.status.titleAlone)
            else -> {
                codes.stored.forEach { list.addItem(row(it, stored = true, CodeStatus.label(pending = false, lightOn = codes.lightOn))) }
                codes.pending.forEach { list.addItem(row(it, stored = false, CodeStatus.label(pending = true, lightOn = codes.lightOn))) }
            }
        }
        return builder.setSingleList(list.build()).build()
    }

    /** Each code on the same plate as the phone's Diagnostics tab, beside its description. */
    private fun row(code: String, stored: Boolean, kind: String) = Row.Builder()
        .setTitle(DtcLibrary.title(code, ObdSession.carMake(carContext), ObdSession.carYear(carContext), ObdSession.carModel(carContext), ObdSession.carEngine(carContext)))
        .addText("$code, $kind")
        .setImage(plate(code, stored), Row.IMAGE_TYPE_LARGE)
        .build()
}
