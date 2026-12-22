package com.smartcam.assistant

import kotlin.math.abs

// No Android code in this file, so it can be tested on a normal computer.

/** Turns the labels from on-device image recognition into one simple "scene" guess. */
object SceneMapper {
    private val food = setOf("food", "dish", "cuisine", "meal", "fruit", "vegetable", "dessert", "cake", "pizza",
        "drink", "coffee", "tableware", "baked goods", "snack", "breakfast", "salad", "bread", "ingredient", "plate")
    private val pets = setOf("dog", "cat", "pet", "puppy", "kitten", "bird", "canidae", "felidae", "carnivore")
    private val sunset = setOf("sunset", "sunrise", "dusk", "dawn", "afterglow", "twilight")
    private val architecture = setOf("building", "architecture", "skyscraper", "tower", "bridge", "house", "city",
        "facade", "monument", "temple", "church", "castle", "palace", "landmark", "urban area", "town")
    private val landscape = setOf("sky", "mountain", "sea", "beach", "lake", "river", "hill", "forest", "tree", "cloud",
        "grassland", "field", "ocean", "water", "valley", "nature", "landscape", "horizon", "sand", "coast", "natural landscape")
    private val closeup = setOf("flower", "petal", "plant", "insect", "leaf", "macro photography", "bee", "butterfly")
    private val indoor = setOf("room", "furniture", "interior design", "living room", "kitchen", "bedroom", "couch",
        "table", "floor", "ceiling", "shelf", "wall")

    private val categories = listOf(
        "Possible sunset or sunrise" to sunset,
        "Possible food photo" to food,
        "Possible pet" to pets,
        "Possible architecture" to architecture,
        "Possible close-up (flower or plant)" to closeup,
        "Possible landscape" to landscape,
        "Possible indoor scene" to indoor
    )

    fun fromLabels(labels: List<Pair<String, Float>>, faceCount: Int, meanLuma: Float): String {
        if (faceCount >= 3) return "Possible group photo"
        // A sunset or sunrise label is rare and specific, so it wins over general sky/landscape labels
        val sunsetScore = labels.filter { it.first.lowercase() in sunset }.sumOf { it.second.toDouble() }.toFloat()
        if (faceCount == 0 && sunsetScore >= 0.6f) return "Possible sunset or sunrise"
        var best = ""
        var bestScore = 0.55f
        for ((name, words) in categories) {
            var score = 0f
            for ((text, conf) in labels) if (text.lowercase() in words) score += conf
            if (score > bestScore) { bestScore = score; best = name }
        }
        return when {
            best == "Possible pet" -> best
            faceCount >= 1 -> "Possible portrait"
            meanLuma < 40f -> "Possible night or very dim scene"
            best.isNotEmpty() -> best
            else -> "General scene (basic guess)"
        }
    }
}

/** Short "why" explanations for the learn-while-shooting feature. */
object Explain {
    fun why(tip: Tip): String = when (tip) {
        Tip.STEADY -> "Moving the phone while the picture is taken smears the photo. Hold it with both hands and keep your elbows close to your body."
        Tip.VERY_DARK -> "In very dark places the camera needs a long time to collect light, so photos come out blurry or grainy. A flash or more light fixes this."
        Tip.FACE_DARK -> "When the light is behind a person, the camera sets itself for the bright background and the face turns dark. Turn so the light falls on their face."
        Tip.TOO_BRIGHT -> "Very bright areas turn pure white and lose all detail. Point away from the light or let the camera lower the brightness."
        Tip.DIM -> "Dim light makes photos look dull and noisy. Moving closer to a window or a lamp helps a lot."
        Tip.TILT -> "A tilted horizon makes a photo feel unsettled. Keeping the line level makes pictures look calm and professional."
        Tip.HEADROOM -> "Leaving a small gap above the head looks natural. Heads touching the top edge feel cramped."
        Tip.CLOSER -> "A small subject gets lost in the picture. Stepping closer makes the person the clear centre of attention."
        Tip.GOOD -> "Light, steadiness and framing all look fine right now. Tap the shutter."
    }
}

/** Looks at a photo that was just taken and says what could be better. */
object ReviewEngine {
    fun review(stats: FrameStats, face: FaceInfo?, shake: Float, tiltDeg: Float, phoneUpright: Boolean): List<String> {
        val out = ArrayList<String>()
        if (shake > CoachEngine.SHAKE_LIMIT) out.add("The phone was moving, so the photo may be slightly blurry. Hold steady next time.")
        if (face != null && face.luma < 85f && stats.edgeMean - face.luma > 45f)
            out.add("The person is darker than the background. Try softer light on their face.")
        if (stats.brightFraction > 0.12f) out.add("Some bright areas lost detail. Try pointing away from the light.")
        if (stats.mean < 75f) out.add("The photo is a little dark. More light would help.")
        else if (stats.mean > 165f) out.add("The photo is quite bright. Less light would keep more detail.")
        if (phoneUpright && abs(tiltDeg) in 3f..25f) out.add("The horizon is slightly tilted.")
        if (face != null && face.top < 0.04f) out.add("The head is very close to the top edge.")
        if (out.isEmpty()) {
            out.add(if (face != null && face.luma in 90f..170f) "Great shot. The person is nicely lit." else "Great shot. Good light and a steady hand.")
        }
        return out.take(3)
    }
}
