package dev.fandiidnaf.depforge.repo

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

data class PomDependency(
    val groupId: String,
    val artifactId: String,
    val version: String?,
    val scope: String = "compile",
    val optional: Boolean = false
) {
    val coordinate: String get() = "$groupId:$artifactId"
}

data class ParsedPom(
    val groupId: String?,
    val artifactId: String?,
    val version: String?,
    val packaging: String,
    val name: String?,
    val description: String?,
    val url: String?,
    val scmUrl: String?,
    val licenses: List<String>,
    val managedDependencies: List<PomDependency>,
    val dependencies: List<PomDependency>,
    val properties: Map<String, String>
) {
    val isBom: Boolean
        get() = packaging == "pom" && managedDependencies.isNotEmpty()
}

object PomParser {

    fun parse(xml: String): ParsedPom? {
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                isNamespaceAware = false
            }
            val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
            val root = doc.documentElement

            val parentEl = childElement(root, "parent")
            val groupId = childText(root, "groupId") ?: parentEl?.let { childText(it, "groupId") }
            val artifactId = childText(root, "artifactId")
            val version = childText(root, "version") ?: parentEl?.let { childText(it, "version") }
            val packaging = childText(root, "packaging")?.lowercase() ?: "jar"
            val name = childText(root, "name")
            val description = childText(root, "description")?.trim()
            val url = childText(root, "url")
            val scmUrl = childElement(root, "scm")?.let { childText(it, "url") ?: childText(it, "connection") }

            val props = mutableMapOf<String, String>()
            if (!groupId.isNullOrBlank()) props["project.groupId"] = groupId
            if (!artifactId.isNullOrBlank()) props["project.artifactId"] = artifactId
            if (!version.isNullOrBlank()) props["project.version"] = version
            childElement(root, "properties")?.let { propEl ->
                val children = propEl.childNodes
                for (i in 0 until children.length) {
                    val node = children.item(i)
                    if (node.nodeType == Node.ELEMENT_NODE) {
                        val value = node.textContent?.trim().orEmpty()
                        if (value.isNotEmpty()) {
                            props[node.nodeName] = value
                        }
                    }
                }
            }

            val licenses = mutableListOf<String>()
            childElement(root, "licenses")?.let { licParent ->
                childElements(licParent, "license").forEach { lic ->
                    childText(lic, "name")?.let(licenses::add)
                }
            }

            val managed = childElement(root, "dependencyManagement")
                ?.let { childElement(it, "dependencies") }
                ?.let { parseDependenciesList(it, props) }
                ?: emptyList()

            val directDeps = childElement(root, "dependencies")
                ?.let { parseDependenciesList(it, props) }
                ?: emptyList()

            ParsedPom(
                groupId = groupId,
                artifactId = artifactId,
                version = version,
                packaging = packaging,
                name = name,
                description = description,
                url = url,
                scmUrl = scmUrl,
                licenses = licenses,
                managedDependencies = managed,
                dependencies = directDeps,
                properties = props
            )
        }.getOrNull()
    }

    private fun parseDependenciesList(depsElement: Element, props: Map<String, String>): List<PomDependency> {
        return childElements(depsElement, "dependency").mapNotNull { depEl ->
            val g = resolveProps(childText(depEl, "groupId"), props)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val a = resolveProps(childText(depEl, "artifactId"), props)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val v = resolveProps(childText(depEl, "version"), props)
            val scope = childText(depEl, "scope")?.lowercase() ?: "compile"
            val optional = childText(depEl, "optional")?.equals("true", ignoreCase = true) == true
            PomDependency(g, a, v, scope, optional)
        }
    }

    private fun resolveProps(raw: String?, props: Map<String, String>): String? {
        if (raw == null) return null
        return Regex("""\$\{([^}]+)}""").replace(raw) { m ->
            props[m.groupValues[1]] ?: m.value
        }
    }

    private fun childElement(parent: Element, tagName: String): Element? {
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n.nodeType == Node.ELEMENT_NODE && n.nodeName == tagName) {
                return n as Element
            }
        }
        return null
    }

    private fun childElements(parent: Element, tagName: String): List<Element> {
        val list = mutableListOf<Element>()
        val nodes = parent.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n.nodeType == Node.ELEMENT_NODE && n.nodeName == tagName) {
                list.add(n as Element)
            }
        }
        return list
    }

    private fun childText(parent: Element, tagName: String): String? {
        return childElement(parent, tagName)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
    }
}
