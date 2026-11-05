package app.daftar.attachment
import androidx.lifecycle.ViewModel
import app.daftar.lock.AppLockController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
@HiltViewModel class DocumentExternalViewModel @Inject constructor(private val lock:AppLockController):ViewModel() {
    fun allow()=lock.allowOneExternalActivity()
}
