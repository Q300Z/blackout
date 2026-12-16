package com.maalsi.blackout.domain

/** The three editorial phases of the app: Prepare — Respond — Recover. */
enum class Phase { PREPARE, RESPOND, RECOVER }

/** Where the "call to action" button at the end of a section leads. */
enum class CtaTarget { NONE, KIT, EMERGENCY, QUIZ }

/** A block of section content, rendered in order by the section reader. */
sealed interface SectionBlock {
    data class Paragraph(val text: String) : SectionBlock
    data class Bullet(val text: String) : SectionBlock
    data class Numbered(val text: String) : SectionBlock
}

/** One of the 7 mandatory sections (Context → Reassurance). */
data class Section(
    val id: Int,
    val title: String,
    val phase: Phase,
    val blocks: List<SectionBlock>,
    /** Concrete action the section ends with. */
    val takeaway: String,
    val ctaLabel: String?,
    val ctaTarget: CtaTarget,
    val sources: String,
)

enum class KitGroup(val title: String) {
    WATER_FOOD("Water & food"),
    LIGHT_POWER("Light & power"),
    INFO_PAPERS("Information & papers"),
}

/** One item of the emergency kit checklist (S4). */
data class KitItem(
    val id: String,
    val group: KitGroup,
    val label: String,
    val hint: String,
)

/** A reflex quiz question (S8). No score, no timer — knowledge only. */
data class QuizQuestion(
    val id: Int,
    val prompt: String,
    val options: List<String>,
    val correctIndex: Int,
    val explanation: String,
)

enum class ShelterStatus { OPEN, OPENING_LATER, CLOSED }

/** A shelter near the user (S6). P1 data is fictional demo data. */
data class Shelter(
    val id: Int,
    val name: String,
    val address: String,
    val distanceMeters: Int,
    val capacity: Int,
    val status: ShelterStatus,
    val amenities: List<String>,
    /** FICTIVE demo coordinates (WGS84) for the P3 demo map — see OQ-2. */
    val lat: Double,
    val lng: Double,
)

/** Emergency contact shown on the offline card (S5). */
data class EmergencyContact(
    val label: String,
    val number: String,
    val note: String,
)