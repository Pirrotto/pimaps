package app.pimaps.next

import org.junit.BeforeClass
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** Reads a strings.xml of the app and resolves R.string ids, as Android would, without a device. */
internal fun resourceStrings(folder: String): Map<String, String> {
    val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$folder/strings.xml"))
    val nodes = doc.getElementsByTagName("string")
    return (0 until nodes.length).associate { i ->
        val e = nodes.item(i)
        e.attributes.getNamedItem("name").nodeValue to
            e.textContent.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n")
    }
}

internal fun resourceLookup(folder: String, locale: Locale): Texts.Lookup {
    val values = resourceStrings(folder)
    val names = Class.forName("app.pimaps.next.R\$string").fields.associate { it.getInt(null) to it.name }
    return Texts.Lookup { id, args ->
        val value = values[names[id]] ?: error("Testo mancante in $folder: ${names[id] ?: id}")
        if (args.isEmpty()) value else String.format(locale, value, *args)
    }
}

internal fun useTexts(folder: String, locale: Locale, language: String) {
    Locale.setDefault(locale)
    val lookup = resourceLookup(folder, locale)
    Texts.install(lookup, lookup, language)
}

/** Tests that check the Italian phrases, identical to version 0.13.0. */
abstract class ItalianTexts {
    companion object {
        @BeforeClass @JvmStatic fun italian() = useTexts("values-it", Locale.ITALY, "it")
    }
}
