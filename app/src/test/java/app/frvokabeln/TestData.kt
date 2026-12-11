package app.frvokabeln

import app.frvokabeln.data.SheetWriter

/**
 * Neutrale Testdaten (frei erfunden, allgemeiner Wortschatz) – ersetzen die frueher mitgelieferten Listen.
 * Syntax wie in assets/curated.json: {a|b} = Alternative, (x) = optional, "+ Adjektiv"/"etwas" = Platzhalter.
 */
object TestData {
    val CURATED: Map<String, List<String>> = linkedMapOf(
        "terminer" to listOf("beenden", "abschließen", "fertigstellen", "zu Ende bringen", "erledigen"),
        "un reproche" to listOf("ein Vorwurf", "eine Rüge", "ein Tadel", "eine Zurechtweisung", "ein Verweis"),
        "un avertissement" to listOf("eine Warnung", "eine Verwarnung", "eine Mahnung", "eine Ermahnung", "ein Hinweis"),
        "une sanction sous forme d’amende" to listOf(
            "eine {Strafe|Sanktion} in Form {einer Geldstrafe|eines Bußgeldes}",
            "eine {Geldstrafe|Geldbuße} als {Strafe|Sanktion}"),
        "une mesure disciplinaire" to listOf("eine {Disziplinarmaßnahme|Disziplinarstrafe|Ordnungsmaßnahme}", "eine disziplinarische {Maßnahme|Strafe}"),
        "à juste titre" to listOf("zu Recht", "mit Recht", "aus gutem Grund", "berechtigterweise"),
        "le projet n’a pas abouti" to listOf("das Projekt hatte keinen Erfolg", "das Projekt ist gescheitert", "das Projekt kam nicht zustande", "das Vorhaben ist gescheitert"),
        "la réunion qui devait tout régler" to listOf("die Sitzung, die alles regeln sollte", "die Besprechung, die alles klären sollte"),
        "le maire se voulait pourtant rassurant" to listOf("der Bürgermeister gab sich {jedoch|dennoch|trotzdem} zuversichtlich", "der Bürgermeister wollte {jedoch|dennoch} beruhigen"),
        "son statut n’est toujours pas fixé" to listOf("sein Status {ist|wurde} {immer noch|noch immer} nicht {festgelegt|geklärt|beschlossen}"),
        "en amont" to listOf("im Vorfeld", "vorab", "im Voraus", "flussaufwärts"),
        "pourtant" to listOf("dennoch", "jedoch", "trotzdem", "allerdings"),
        "de ce fait" to listOf("deshalb", "daher", "infolgedessen", "aus diesem Grund"),
        "un constat sévère" to listOf("ein {strenger|harter|schonungsloser} Befund", "eine {strenge|harte|schonungslose} Feststellung"),
        "une façon de sonder l’opinion" to listOf("eine {Art|Möglichkeit|Methode}, die {Meinung|Stimmung} {auszuloten|zu erkunden|zu testen}"),
        "sans avance de frais" to listOf("ohne Kosten vorstrecken zu müssen", "ohne Vorkasse", "ohne Vorauszahlung"),
        "des frais prélevés aux clients" to listOf("von den Kunden erhobene Gebühren", "den Kunden berechnete Gebühren"),
        "un possible départ des clients vers d’autres magasins" to listOf("eine mögliche Abwanderung der Kunden zu anderen {Geschäften|Läden}"),
        "se vouloir + adjectif" to listOf("sich + Adjektiv geben", "+ Adjektiv sein wollen"),
        "aboutir (à)" to listOf("(zu etwas) führen", "zu einem Ergebnis führen", "zustande kommen", "gelingen"),
        "revoir leurs habitudes" to listOf("ihre Gewohnheiten {überdenken|überprüfen|ändern}"),
        "une dérogation" to listOf("eine Ausnahmegenehmigung", "eine Ausnahme", "eine Sondergenehmigung", "eine Abweichung"),
        "une inadéquation" to listOf("eine Diskrepanz", "ein Missverhältnis", "eine Unangemessenheit"),
        "le rayonnement" to listOf("die Ausstrahlung", "die Strahlung", "der Einfluss", "das Ansehen"),
        "endiguer" to listOf("eindämmen", "aufhalten", "eingrenzen"),
        "anecdotique" to listOf("nebensächlich", "zweitrangig", "belanglos", "anekdotisch"),
        "le constat" to listOf("die Feststellung", "der Befund", "die Bilanz"),
        "le report" to listOf("die Verschiebung", "der Aufschub", "die Vertagung"),
        "le lancement" to listOf("der Start", "die Einführung", "der Beginn", "die Markteinführung"),
        "refléter" to listOf("widerspiegeln", "spiegeln", "wiedergeben"),
        "puissant" to listOf("mächtig", "stark", "kräftig", "einflussreich"),
        "implacable" to listOf("unerbittlich", "gnadenlos", "schonungslos", "unnachgiebig"),
        "dénouer" to listOf("lösen", "aufknoten", "entwirren", "klären"),
        "le dossier" to listOf("die Akte", "das Dossier", "die Angelegenheit", "die Unterlagen"),
        "acter" to listOf("festhalten", "beschließen", "zu Protokoll nehmen"),
        "seulement voilà" to listOf("nur leider", "allerdings", "das Problem ist nur"),
        "une redevance" to listOf("eine Gebühr", "eine Abgabe", "ein Entgelt", "eine Lizenzgebühr"),
        "pertinent / pertinente" to listOf("relevant", "zutreffend", "treffend", "sachdienlich"),
    )

    /** Beispielliste im alten Format (nur Spalte A), alle Eintraege mit kuratierter Uebersetzung. */
    fun simpleList(): ByteArray = SheetWriter.write(listOf("Liste" to (listOf(listOf("Französisch")) + CURATED.keys.map { listOf(it) })))

    /** Beispielliste im Format ab V3: A Französisch, B beste Übersetzung, C ff. weitere (auch mit ";"). */
    val NEW_FORMAT: List<List<String>> = listOf(
        listOf("la cabane", "die Hütte", "die Bude; die Baracke"),
        listOf("en fin de compte", "letztlich", "letzten Endes", "unterm Strich"),
        listOf("seconder", "jdm. zur Seite stehen", "unterstützen; helfen"),
        listOf("en avoir assez de", "die Nase voll haben von", "genug haben von"),
        listOf("les critiques essuyées", "die Kritik, die man einstecken musste", "die Kritik, die man hinnehmen musste"),
        listOf("la gouttière", "die Dachrinne", "die Regenrinne"),
        listOf("la mairie", "das Rathaus"),
        listOf("le trottoir", "der Bürgersteig", "der Gehweg"),
        listOf("s’en sortir", "zurechtkommen", "es schaffen"),
        listOf("un défi", "eine Herausforderung"),
        listOf("le quotidien", "der Alltag", "die Tageszeitung"),
        listOf("un nichoir", "der Nistkasten"),
    )

    fun newFormatList(): ByteArray = SheetWriter.write(listOf("Vokabeln" to (listOf(listOf("Französisch", "Deutsch", "Weitere")) + NEW_FORMAT)))
}
