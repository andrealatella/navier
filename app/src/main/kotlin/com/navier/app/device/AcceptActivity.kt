package com.navier.app.device

import android.app.Activity
import android.os.Bundle
import com.navier.app.NavierApp

class AcceptActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pilot = (application as NavierApp).graph.pilot
        pilot.escort.value?.proposal?.let { pilot.accept(sent = Maps.navigate(this, it.route)) }
        finish()
    }
}
