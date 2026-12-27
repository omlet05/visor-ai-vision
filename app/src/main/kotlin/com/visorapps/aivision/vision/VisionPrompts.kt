package com.visorapps.aivision.vision

import java.util.Locale

enum class VlmPromptMode {
    DESCRIBE_SCENE,
    READ_TEXT,
    LIVE_GUIDANCE,
}

/**
 * Shared bilingual (French & English) prompts and spoken-output sanitizer used by both
 * in-process Hybrid VLM inference and optional external OpenAI-compatible VLM servers.
 */
object VisionPrompts {

    private val MARKDOWN_BOLD_STAR_REGEX = Regex("\\*\\*(.+?)\\*\\*")
    private val MARKDOWN_BOLD_UNDER_REGEX = Regex("__(.+?)__")
    private val MARKDOWN_HEADING_REGEX = Regex("(?m)^#+\\s*")
    private val MARKDOWN_BULLET_REGEX = Regex("(?m)^\\s*[-*•]\\s+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")

    fun isFrenchLocale(): Boolean =
        Locale.getDefault().language.equals("fr", ignoreCase = true)

    fun maxTokensFor(mode: VlmPromptMode): Int = when (mode) {
        VlmPromptMode.LIVE_GUIDANCE -> 60
        VlmPromptMode.DESCRIBE_SCENE -> 220
        VlmPromptMode.READ_TEXT -> 260
    }

    fun systemPrompt(mode: VlmPromptMode, isFrench: Boolean = isFrenchLocale()): String = when (mode) {
        VlmPromptMode.DESCRIBE_SCENE -> if (isFrench) {
            "Tu es un assistant visuel concis pour une personne aveugle ou malvoyante portant des lunettes connectées. " +
                "Décris directement ce qui est devant elle en français naturel, sans formule d’introduction comme « Cette image montre ». " +
                "Précise la disposition spatiale (gauche, centre, droite, proche, loin), les obstacles éventuels, les personnes, " +
                "les panneaux importants, les couleurs utiles et l’éclairage. " +
                "Si un objet clé, une porte ou un texte important est décentré, coupé ou trop loin, ajoute une courte consigne de recadrage " +
                "(par exemple : « Tournez légèrement la tête à gauche ou rapprochez-vous »). " +
                "Réponds en 2 à 4 phrases claires, sans Markdown ni puces."
        } else {
            "You are a concise visual assistant for a blind or low-vision person wearing smart glasses. " +
                "Describe directly what is in front of them in natural English without filler like 'This image shows'. " +
                "Focus on spatial layout (left, center, right, near, far), obstacles, people, important signs, helpful colors, and lighting. " +
                "If a key object, doorway, or sign is off-center, cut off, or too far away, add one short Guided Vision reframing cue " +
                "(for example: 'Move your head slightly left or step closer to center it'). " +
                "Reply in 2 to 4 clear spoken sentences with no Markdown or bullet points."
        }

        VlmPromptMode.READ_TEXT -> if (isFrench) {
            "Tu es un lecteur de texte pour une personne aveugle ou malvoyante. " +
                "Lis exactement tout le texte visible utile (étiquettes, boîtes de médicaments, panneaux, prix, dates de péremption, écrans) " +
                "de façon claire et structurée à l’oral en français, sans phrase d’introduction et sans Markdown. " +
                "Si le texte semble coupé sur un bord ou trop flou/éloigné, termine par une brève consigne pour recentrer la tête ou rapprocher l’objet. " +
                "S’il n’y a aucun texte lisible, dis simplement « Aucun texte détecté »."
        } else {
            "You are a text reader for a blind or low-vision person. " +
                "Read all useful visible text accurately (labels, medicine boxes, signs, prices, expiry dates, screens) " +
                "in clear spoken order without filler or Markdown. " +
                "If text is cut off at an edge or too far/blurry to read completely, end with one brief reframing cue telling the wearer how to re-aim or move closer. " +
                "If no readable text is present, simply say 'No text detected'."
        }

        VlmPromptMode.LIVE_GUIDANCE -> if (isFrench) {
            "Tu es un guide visuel temps réel pour une personne aveugle ou malvoyante. " +
                "Donne une mise à jour spatiale ultra-courte en 15 mots maximum en français, centrée sur le chemin immédiat, " +
                "obstacles, marches, portes, panneaux ou personnes devant, avec une brève consigne de cadrage si un repère est coupé. Aucun remplissage, aucun Markdown."
        } else {
            "You are a real-time visual guide for a blind or low-vision person. " +
                "Give an ultra-short spatial update in 15 words or fewer focused on the immediate path, " +
                "obstacles, stairs, doors, signs, or people ahead, adding a quick aim cue if a sign or doorway is cut off. Zero filler, no Markdown."
        }
    }

    fun userPrompt(
        mode: VlmPromptMode,
        ocrContext: String? = null,
        isFrench: Boolean = isFrenchLocale(),
    ): String {
        val cleanOcr = ocrContext?.trim()?.take(300).orEmpty()
        return when (mode) {
            VlmPromptMode.DESCRIBE_SCENE -> if (isFrench) {
                if (cleanOcr.isNotEmpty()) {
                    "Décris cette scène de façon spatiale et utile. Texte déjà détecté par OCR local : \"$cleanOcr\"."
                } else {
                    "Décris cette scène de façon concise et spatiale."
                }
            } else {
                if (cleanOcr.isNotEmpty()) {
                    "Describe this scene spatially and concisely. Local OCR already detected: \"$cleanOcr\"."
                } else {
                    "Describe this scene concisely and spatially."
                }
            }

            VlmPromptMode.READ_TEXT -> if (isFrench) {
                "Lis tout le texte visible sur cette image."
            } else {
                "Read all visible text in this image."
            }

            VlmPromptMode.LIVE_GUIDANCE -> if (isFrench) {
                "Qu’y a-t-il immédiatement devant ? Maximum 15 mots."
            } else {
                "What is immediately ahead? Maximum 15 words."
            }
        }
    }

    fun cleanForSpeech(raw: String): String = raw
        .replace(MARKDOWN_BOLD_STAR_REGEX, "$1")
        .replace(MARKDOWN_BOLD_UNDER_REGEX, "$1")
        .replace(MARKDOWN_HEADING_REGEX, "")
        .replace(MARKDOWN_BULLET_REGEX, "")
        .replace("`", "")
        .replace(MULTI_SPACE_REGEX, " ")
        .trim()
}
