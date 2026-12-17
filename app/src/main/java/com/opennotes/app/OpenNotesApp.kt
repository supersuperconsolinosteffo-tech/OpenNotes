package com.opennotes.app

import android.app.Application
import com.opennotes.app.data.NotebookRepository

class OpenNotesApp : Application() {
    lateinit var repository: NotebookRepository
        private set

    override fun onCreate() {
        super.onCreate()
        repository = NotebookRepository(applicationContext)
    }
}
