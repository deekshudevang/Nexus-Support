package com.meshlink.app.ui.medical

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.meshlink.app.domain.model.EmergencyContact
import com.meshlink.app.domain.repository.NearbyRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

data class MedicalProfileState(
    val fullName:          String                = "",
    val bloodGroup:        String                = "",
    val allergies:         String                = "",
    val medications:       String                = "",
    val emergencyContacts: List<EmergencyContact> = emptyList(),
    val isSaved: Boolean = false
)

val bloodGroups = listOf("A+", "A-", "B+", "B-", "O+", "O-", "AB+", "AB-")

@HiltViewModel
class MedicalProfileViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val nearbyRepository: NearbyRepository
) : ViewModel() {

    companion object {
        const val PREFS_NAME = MedicalProfileStore.LEGACY_PREFS_NAME
        const val KEY_FULL_NAME          = MedicalProfileStore.KEY_FULL_NAME
        const val KEY_BLOOD_GROUP        = MedicalProfileStore.KEY_BLOOD_GROUP
        const val KEY_ALLERGIES          = MedicalProfileStore.KEY_ALLERGIES
        const val KEY_MEDICATIONS        = MedicalProfileStore.KEY_MEDICATIONS
        const val KEY_EMERGENCY_CONTACTS = MedicalProfileStore.KEY_EMERGENCY_CONTACTS
    }

    /** Emits Unit when profile is saved and the screen should navigate back. */
    private val _profileSaved = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val profileSaved: SharedFlow<Unit> = _profileSaved.asSharedFlow()

    private val _state = MutableStateFlow(MedicalProfileStore.load(context))
    val state: StateFlow<MedicalProfileState> = _state

    fun onNameChanged(name: String)        { _state.update { it.copy(fullName    = name,        isSaved = false) } }
    fun onBloodGroupSelected(bg: String)   { _state.update { it.copy(bloodGroup  = bg,          isSaved = false) } }
    fun onAllergiesChanged(text: String)   { _state.update { it.copy(allergies   = text,        isSaved = false) } }
    fun onMedicationsChanged(text: String) { _state.update { it.copy(medications = text,        isSaved = false) } }

    fun addContact(name: String, relation: String, phone: String) {
        _state.update { s ->
            s.copy(
                emergencyContacts = s.emergencyContacts + EmergencyContact(
                    id = UUID.randomUUID().toString(),
                    name = name, relation = relation, phone = phone
                ),
                isSaved = false
            )
        }
    }

    fun removeContact(id: String) {
        _state.update { s ->
            s.copy(emergencyContacts = s.emergencyContacts.filterNot { it.id == id }, isSaved = false)
        }
    }

    fun saveProfile() {
        MedicalProfileStore.save(context, _state.value)

        _state.update { it.copy(isSaved = true) }

        // Restart advertising only (not discovery) so the updated display name
        // takes effect without killing existing peer connections.
        nearbyRepository.restartAdvertisingOnly()

        // Emit navigation-back signal after a short delay so user sees "Profile Saved"
        viewModelScope.launch {
            delay(800)
            _profileSaved.emit(Unit)
        }
    }
}
