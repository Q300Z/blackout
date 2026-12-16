package com.maalsi.blackout.data

import com.maalsi.blackout.domain.CtaTarget
import com.maalsi.blackout.domain.EmergencyContact
import com.maalsi.blackout.domain.KitGroup
import com.maalsi.blackout.domain.KitItem
import com.maalsi.blackout.domain.Phase
import com.maalsi.blackout.domain.QuizQuestion
import com.maalsi.blackout.domain.Section
import com.maalsi.blackout.domain.SectionBlock.Bullet
import com.maalsi.blackout.domain.SectionBlock.Numbered
import com.maalsi.blackout.domain.SectionBlock.Paragraph
import com.maalsi.blackout.domain.Shelter
import com.maalsi.blackout.domain.ShelterStatus

/**
 * Embedded editorial content (EN), extracted from the MAALSI handout and
 * CONTENT.md. Everything ships inside the APK: the app works fully offline,
 * in airplane mode, with no network calls at all in P1.
 */
object ContentRepository {

    val homeHeadline = "You are prepared. Here is what to do, step by step."
    val reassuranceBanner = "You come first."

    // ---------------------------------------------------------------- Sections

    val sections: List<Section> = listOf(
        Section(
            id = 1,
            title = "Context",
            phase = Phase.PREPARE,
            blocks = listOf(
                Paragraph(
                    "A blackout is a nationwide loss of electricity: generators and the " +
                        "high-voltage grid can no longer balance supply and demand. France's " +
                        "grid is closely monitored by RTE, and operators have protocols for " +
                        "stress situations — but like any large system, the grid can " +
                        "occasionally struggle under stress: winter peaks, extreme weather, " +
                        "maintenance incidents."
                ),
                Paragraph(
                    "What matters for you: a blackout is planned for, not improvised. The " +
                        "measures in this app are the same ones public authorities recommend " +
                        "to households. Thirty minutes of preparation this week covers almost " +
                        "everything."
                ),
            ),
            takeaway = "Most impacts are temporary and known. Thirty minutes now covers almost everything.",
            ctaLabel = "Start with your kit →",
            ctaTarget = CtaTarget.KIT,
            sources = "Sources: RTE, service-public.fr",
        ),
        Section(
            id = 2,
            title = "What could be affected",
            phase = Phase.PREPARE,
            blocks = listOf(
                Bullet("At home: lights, heating, water pumps, fridge and freezer, internet box."),
                Bullet("At work: servers and connectivity, elevators, access control, badge readers."),
                Bullet("In the city: traffic lights, public transport, water supply in upper floors."),
                Bullet("Health: medical devices needing power, elevators for people with reduced mobility."),
                Paragraph(
                    "Most impacts are temporary and known: they end when the grid restarts, " +
                        "and each one has a standard response in this app. Knowing the list " +
                        "is half the answer."
                ),
            ),
            takeaway = "Knowing the list is half the answer.",
            ctaLabel = "Check which of these apply to you →",
            ctaTarget = CtaTarget.NONE,
            sources = "Sources: RTE, Enedis",
        ),
        Section(
            id = 3,
            title = "How to prepare",
            phase = Phase.PREPARE,
            blocks = listOf(
                Paragraph("Three boxes cover 90 % of the basics:"),
                Bullet("Water & food: 2–3 L per person per day, 3-day reserve; canned food; manual can opener."),
                Bullet("Light & power: flashlight (not candles), power banks, batteries, battery radio."),
                Bullet("Information & papers: saved numbers (emergency card), small cash, IDs and meds list."),
                Paragraph(
                    "Add: agree a meeting point with your family; charge devices now; save the " +
                        "key content of this app while you still have internet."
                ),
                Paragraph("Rule of thumb from the official guidance: plan for 72 hours at home, keeping 6 litres of water per person."),
            ),
            takeaway = "72 hours of autonomy. 6 L of water per person. Three boxes cover 90 % of it.",
            ctaLabel = "Fill your kit →",
            ctaTarget = CtaTarget.KIT,
            sources = "Sources: service-public.fr, 112 recommendations",
        ),
        Section(
            id = 4,
            title = "How to respond",
            phase = Phase.RESPOND,
            blocks = listOf(
                Paragraph("When the lights go out, in order:"),
                Numbered("Stay calm and breathe. Panic is the only real emergency."),
                Numbered("Check official information (radio, this app, operator pages when available)."),
                Numbered("Charge your phone, switch to flashlight mode; send a quick \u201cOK\u201d message to family."),
                Numbered("Close the fridge and freezer — keep them closed as long as possible."),
                Numbered("Do not use elevators. Take the stairs."),
                Numbered("Check on neighbours, especially older or isolated ones — knock or call."),
            ),
            takeaway = "Stay calm, inform, protect, check on others.",
            ctaLabel = "Open the emergency card →",
            ctaTarget = CtaTarget.EMERGENCY,
            sources = "Sources: 112, service-public.fr",
        ),
        Section(
            id = 5,
            title = "Safety during the outage",
            phase = Phase.RESPOND,
            blocks = listOf(
                Bullet("Elevators: never enter; if trapped, stay inside and use the alarm/intercom."),
                Bullet("Food: fridge stays closed — safe ~4 h; full freezer ~48 h if unopened. When in doubt, throw it out."),
                Bullet("Light: flashlight or battery lamp; candles are a fire risk near curtains."),
                Bullet("Heating / cooling: dress in layers, close rooms; in heat, the coolest room is the lowest floor at night."),
                Bullet("Appliances: unplug sensitive electronics; after power returns, plug them back one by one, waiting a minute between each."),
                Bullet("Generators: never indoors or in a garage — carbon monoxide kills silently."),
                Bullet("Water: if building pumps stop, stored water is your reserve; boil or follow official advice before drinking from unknown sources."),
            ),
            takeaway = "No candles, no lifts, no indoor generators.",
            ctaLabel = "Save this list to your card →",
            ctaTarget = CtaTarget.EMERGENCY,
            sources = "Sources: 112, service-public.fr",
        ),
        Section(
            id = 6,
            title = "How to recover",
            phase = Phase.RECOVER,
            blocks = listOf(
                Paragraph("Power usually returns gradually, zone by zone:"),
                Bullet("Plug sensitive devices back one at a time; expect short flickers."),
                Bullet("Report outages and damage via official channels (Enedis page/app) when the network allows."),
                Bullet("At work, follow MAALSI Corp's return-to-office plan: manager briefs, server checks."),
                Bullet("Check on your circle again; share water or charges if someone ran out."),
                Bullet("Expect official updates: this app relays them phone-to-phone when the internet is down."),
            ),
            takeaway = "One device at a time, and look out for each other.",
            ctaLabel = "Test your reflexes →",
            ctaTarget = CtaTarget.QUIZ,
            sources = "Sources: Enedis, RTE",
        ),
        Section(
            id = 7,
            title = "Reassurance",
            phase = Phase.RECOVER,
            blocks = listOf(
                Paragraph(
                    "You now know exactly what to do before, during and after — and MAALSI Corp " +
                        "has prepared you for it: the emergency card, the shelter list, the mesh " +
                        "alerts and a safety officer who answers. A blackout is an inconvenience " +
                        "with a plan, not a risk you face alone."
                ),
                Paragraph(
                    "Take five minutes to fill your kit and save this card. That is the whole " +
                        "job. You are prepared."
                ),
            ),
            takeaway = "Fill your kit, save your card. That is the whole job.",
            ctaLabel = "Fill your kit →",
            ctaTarget = CtaTarget.KIT,
            sources = "Sources: MAALSI Corp crisis team",
        ),
    )

    // ------------------------------------------------------------- Kit (S4)

    val kitItems: List<KitItem> = listOf(
        KitItem("water_reserve", KitGroup.WATER_FOOD, "3-day water reserve", "2–3 L per person per day — 6 L for 72 h."),
        KitItem("canned_food", KitGroup.WATER_FOOD, "Canned food", "No cooking needed; check dates twice a year."),
        KitItem("can_opener", KitGroup.WATER_FOOD, "Manual can opener", "Small, cheap, indispensable."),
        KitItem("flashlight", KitGroup.LIGHT_POWER, "Flashlight + spare batteries", "A flashlight, not candles."),
        KitItem("power_banks", KitGroup.LIGHT_POWER, "Power banks ×2", "Charge them now, while you can."),
        KitItem("battery_radio", KitGroup.LIGHT_POWER, "Battery radio", "Keeps you on official information."),
        KitItem("saved_numbers", KitGroup.INFO_PAPERS, "Emergency numbers saved", "The emergency card does this for you."),
        KitItem("small_cash", KitGroup.INFO_PAPERS, "Small cash", "Card machines need power."),
        KitItem("ids_meds", KitGroup.INFO_PAPERS, "IDs and meds list", "Photos on your phone + paper copy."),
        KitItem("meeting_point", KitGroup.INFO_PAPERS, "Family meeting point", "Agree it now, not during the outage."),
        KitItem("charged_devices", KitGroup.INFO_PAPERS, "Devices charged", "Charge tonight, check every 6 months."),
        KitItem("first_aid", KitGroup.INFO_PAPERS, "Basic first-aid kit", "Especially if someone at home needs regular care."),
    )

    // ------------------------------------------------------------- Quiz (S8)

    val quizQuestions: List<QuizQuestion> = listOf(
        QuizQuestion(
            id = 1,
            prompt = "Lights out. What is your first action?",
            options = listOf(
                "Light candles everywhere",
                "Flashlight + charged phone",
                "Call 112 right away",
            ),
            correctIndex = 1,
            explanation = "Light and information first. Call 112 only for a real danger to life.",
        ),
        QuizQuestion(
            id = 2,
            prompt = "How much water should each person plan for?",
            options = listOf(
                "1 L, for one day",
                "2–3 L per day, 3-day reserve",
                "No reserve needed, taps always work",
            ),
            correctIndex = 1,
            explanation = "2–3 L per person per day, stored for 3 days (72 h). Official guidance: 6 L per person.",
        ),
        QuizQuestion(
            id = 3,
            prompt = "What do you do with the fridge during an outage?",
            options = listOf(
                "Keep it closed as long as possible",
                "Open it to let heat out",
                "Unplug it and leave the door open",
            ),
            correctIndex = 0,
            explanation = "Closed, it stays safe ~4 h; a full freezer ~48 h unopened. When in doubt, throw it out.",
        ),
        QuizQuestion(
            id = 4,
            prompt = "An elevator during the outage?",
            options = listOf(
                "Use it slowly, it is faster",
                "Never enter; if trapped, stay inside and use the alarm",
                "Force the doors if it stops",
            ),
            correctIndex = 1,
            explanation = "Never enter. If trapped, stay inside and use the alarm/intercom.",
        ),
        QuizQuestion(
            id = 5,
            prompt = "Power returns. How do you reconnect your devices?",
            options = listOf(
                "Everything at once, it is faster",
                "Only the fridge first",
                "Sensitive devices one by one, a minute apart",
            ),
            correctIndex = 2,
            explanation = "Plug sensitive electronics back one at a time; expect short flickers.",
        ),
        QuizQuestion(
            id = 6,
            prompt = "You are deaf or hard of hearing. Which emergency number do you text?",
            options = listOf(
                "17",
                "114",
                "18",
            ),
            correctIndex = 1,
            explanation = "114 is the emergency number by text (SMS), available 24/7 for deaf or hard-of-hearing people.",
        ),
    )

    // ---------------------------------------------------------- Shelters (S6)

    /**
     * FICTIVE demo shelters for P1. Real geolocated shelter data (and a real
     * offline map) comes later; distances here are made up and sorted.
     */
    val shelters: List<Shelter> = listOf(
        Shelter(
            id = 1,
            name = "MAALSI Corp HQ — community hall",
            address = "12 rue des Lumières, 75011 Paris (demo)",
            distanceMeters = 180,
            capacity = 220,
            status = ShelterStatus.OPEN,
            amenities = listOf("Charging points", "Water", "First aid"),
            lat = 48.8608,
            lng = 2.3784,
        ),
        Shelter(
            id = 2,
            name = "Jean-Jaurès gymnasium",
            address = "8 avenue Jean-Jaurès, 75019 Paris (demo)",
            distanceMeters = 420,
            capacity = 350,
            status = ShelterStatus.OPEN,
            amenities = listOf("Heating", "Rest area"),
            lat = 48.8805,
            lng = 2.3890,
        ),
        Shelter(
            id = 3,
            name = "Elementary school — east wing",
            address = "3 rue du Moulin, 75012 Paris (demo)",
            distanceMeters = 900,
            capacity = 140,
            status = ShelterStatus.OPENING_LATER,
            amenities = listOf("Opens 18:00", "Water"),
            lat = 48.8490,
            lng = 2.3950,
        ),
        Shelter(
            id = 4,
            name = "Municipal library",
            address = "21 place Verte, 75004 Paris (demo)",
            distanceMeters = 1200,
            capacity = 90,
            status = ShelterStatus.OPEN,
            amenities = listOf("Quiet room", "Charging points"),
            lat = 48.8545,
            lng = 2.3620,
        ),
        Shelter(
            id = 5,
            name = "Saint-Paul sports complex",
            address = "45 boulevard Saint-Paul, 75010 Paris (demo)",
            distanceMeters = 1600,
            capacity = 500,
            status = ShelterStatus.OPEN,
            amenities = listOf("Water", "Medical post", "Pet area"),
            lat = 48.8690,
            lng = 2.3640,
        ),
        Shelter(
            id = 6,
            name = "Riverside community center",
            address = "6 quai des Rives, 75013 Paris (demo)",
            distanceMeters = 2100,
            capacity = 120,
            status = ShelterStatus.CLOSED,
            amenities = listOf("Reopens when roads are confirmed safe"),
            lat = 48.8330,
            lng = 2.3690,
        ),
    ).sortedBy { it.distanceMeters }

    // ---------------------------------------------------- Emergency card (S5)

    val emergencyContacts: List<EmergencyContact> = listOf(
        EmergencyContact("European emergency", "112", "Any emergency — life danger only"),
        EmergencyContact("Fire and rescue", "18", "Fire, rescue"),
        EmergencyContact("Medical (SAMU)", "15", "Medical emergency"),
        EmergencyContact("Police", "17", "Police"),
        EmergencyContact("Emergency by SMS", "114", "Deaf or hard of hearing, 24/7"),
        EmergencyContact("Enedis power cut line", "09 72 67 50 75", "24/7. Replace the last digits with your department number."),
    )

    val keyActions: List<String> = listOf(
        "Stay calm and breathe.",
        "Check official information only.",
        "Charge your phone, switch on the flashlight.",
        "Close the fridge, never use elevators.",
        "Check on your neighbours.",
        "Follow the mesh alerts when the internet is down.",
    )
}