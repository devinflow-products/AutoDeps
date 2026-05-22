package org.elwit

import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.module.Module
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.awt.RelativePoint
import com.intellij.task.ProjectTaskManager
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiImportStaticStatement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.psi.XmlElementFactory
import com.intellij.psi.xml.XmlFile
import com.intellij.psi.xml.XmlTag
import com.intellij.icons.AllIcons
import com.intellij.ui.HyperlinkLabel
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.panels.VerticalLayout
import com.intellij.ui.content.ContentFactory
import com.intellij.ui.table.JBTable
import com.google.gson.JsonParser
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import com.intellij.util.IconUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import org.jetbrains.idea.maven.project.MavenProjectsManager
import org.elwit.maven.LocalMavenRepositoryIndex
import org.elwit.maven.LocalMavenRepositoryResolver
import org.elwit.maven.MavenSettingsXmlSupport
import org.elwit.settings.DemoPluginProjectSettings
import org.elwit.settings.DemoPluginSettingsState
import com.intellij.util.Alarm
import com.intellij.openapi.roots.ProjectRootManager
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Font
import java.awt.FlowLayout
import java.awt.Point
import java.awt.Toolkit
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.Icon
import javax.swing.AbstractCellEditor
import javax.swing.JButton
import javax.swing.JFileChooser
import javax.swing.JTable
import javax.swing.JPanel
import javax.swing.JTextArea
import javax.swing.SwingConstants
import javax.swing.table.DefaultTableModel
import javax.swing.table.TableCellEditor
import javax.swing.table.TableCellRenderer
import javax.swing.filechooser.FileNameExtensionFilter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.URL
import java.nio.charset.StandardCharsets
import java.io.IOException
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class MyToolWindowFactory : ToolWindowFactory {
    private val log = Logger.getInstance(MyToolWindowFactory::class.java)

    override fun shouldBeAvailable(project: Project) = true

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        // Defer UI until the project is initialized (can happen during early project restore).
        DumbService.getInstance(project).runWhenSmart {
            if (project.isDisposed) return@runWhenSmart
            try {
                val myToolWindow = MyToolWindow(project)
                val content = ContentFactory.getInstance().createContent(myToolWindow.getContent(), null, false)
                toolWindow.contentManager.addContent(content)
            } catch (t: Throwable) {
                log.error("Failed to initialize Demo tool window", t)
            }
        }
    }

    class MyToolWindow(private val project: Project) {
        companion object {
            private const val CHECK = "\u2714"
            private const val CROSS = "\u2716"
            private const val STEP_1 = "Scanning Java source files..."
            private const val STEP_2 = "Detecting unresolved imports and missing classes..."
            private const val STEP_3 = "Searching Maven repositories for matching artifacts..."
            private const val STEP_4 = "Updating pom.xml with required dependencies..."
            private const val STEP_5 = "Resolving Maven dependencies using IntelliJ Maven reload..."
            private const val STEP_6 = "Reloading IntelliJ Maven project and indexing sources..."
            private const val TOTAL_ANALYSIS_STEPS = 6
            private const val SEARCH_PROGRESS_STATUS_INTERVAL = 5
            private const val PROJECT_STATUS_TITLE = "Project Status"
            private const val NO_MATCHING_DEPENDENCY_RECOMMENDATION =
                "Consider adding the correct API with the right package structure; verify the import path and class name match the library you intend to use."
            private const val MAVEN_CENTRAL_SOLR_BASE = "https://search.maven.org/solrsearch/select"
            private const val MAVEN_CENTRAL_METADATA_BASE = "https://repo1.maven.org/maven2"
            private const val SOLR_CONNECT_TIMEOUT_MS = 30_000
            private const val SOLR_READ_TIMEOUT_MS = 30_000
            private const val SOLR_MAX_ATTEMPTS = 3
            private const val SOLR_RETRY_BACKOFF_MS = 1_000L
            private const val METADATA_CONNECT_TIMEOUT_MS = 15_000
            private const val METADATA_READ_TIMEOUT_MS = 15_000
            private const val FAST_PATH_MODEL_REFRESH_DELAY_MS = 250L
            private const val FULL_PATH_MODEL_REFRESH_DELAY_MS = 1500L
            private const val MAVEN_RELOAD_WAIT_TIMEOUT_MS = 60_000L
            private const val MAVEN_RELOAD_POLL_INTERVAL_MS = 250L
            private const val DEPENDENCY_SEARCH_MAX_PARALLELISM = 6
            private const val IMPORT_SCAN_PROGRESS_INTERVAL = 25
            private val WELL_KNOWN_PACKAGE_COORDINATES = linkedMapOf(
                "com.google.common" to ("com.google.guava" to "guava"),
                "org.apache.commons.lang3" to ("org.apache.commons" to "commons-lang3"),
                "org.apache.commons.io" to ("commons-io" to "commons-io"),
                "org.apache.commons.net" to ("commons-net" to "commons-net"),
                "org.slf4j" to ("org.slf4j" to "slf4j-api"),
                "org.junit.jupiter" to ("org.junit.jupiter" to "junit-jupiter-api"),
                "jakarta.xml.bind" to ("jakarta.xml.bind" to "jakarta.xml.bind-api"),
            )
            private val PANEL_BACKGROUND = JBColor.namedColor("Panel.background", UIUtil.getPanelBackground())
            private val SECTION_BACKGROUND = JBColor.namedColor("Component.background", UIUtil.getPanelBackground())
            private val BORDER_COLOR = JBColor.namedColor("Component.borderColor", JBColor.border())
            private val ACCENT_COLOR = JBColor.namedColor("Link.activeForeground", JBColor(0x2F6BFF, 0x7AA2FF))
            private val SUCCESS_COLOR = JBColor.namedColor("Actions.Green", JBColor(0x2E7D32, 0x73D880))
            private val ERROR_COLOR = JBColor.namedColor("Actions.Red", JBColor(0xC75450, 0xF28B82))
        }

        private data class UnresolvedImport(val fqName: String, val onlyFromTestSources: Boolean)
        private data class UnresolvedImportLocation(
            val fqName: String,
            val onlyFromTestSources: Boolean,
            val ownerFile: VirtualFile,
            val ownerDisplayPath: String,
            val ownerModuleName: String?,
            val ownerPomPath: String?,
        )
        private data class UnresolvedClassIssue(
            val ownerFile: VirtualFile,
            val ownerDisplayPath: String,
            val unresolvedImports: List<String>,
        )
        private data class ResolutionReportRow(
            val unresolvedApi: String,
            val unresolvedApis: List<String> = listOf(unresolvedApi),
            val targetPomPaths: List<String> = emptyList(),
            val dependency: MavenDependency?,
            var addedToPom: Boolean,
            var stillUnresolved: Boolean,
            val recommendations: List<String> = emptyList(),
        )
        private data class AnalysisReport(
            val rows: List<ResolutionReportRow>,
            val downloadsOk: Boolean,
        )
        private data class MavenReloadResult(
            val classpathReady: Boolean,
            val timedOut: Boolean,
        )
        private data class SearchResolution(
            val unresolvedImport: UnresolvedImport,
            val dependency: MavenDependency?,
            val fromLocalRepository: Boolean,
        )
        private enum class SearchApiType {
            SOLR,
            ARTIFACTORY,
            NEXUS,
        }
        private data class SearchEndpoint(
            val url: String,
            val apiType: SearchApiType,
            val source: String,
        )
        private data class ArtifactEvolutionSnapshot(
            val allVersions: List<String>,
            val classVersions: List<String>,
            val alternativeArtifacts: List<MavenDependency>,
            val relocatedCandidates: List<String>,
        )
        private data class ResolvedArtifactsResult(
            val dependencies: Set<MavenDependency>,
            val importToDependency: Map<String, MavenDependency>,
            val allFromLocalRepository: Boolean = false,
        )
        private data class MavenSettingsFiles(
            val userSettings: File?,
            val globalSettings: File?,
        )
        private data class SummaryRow(
            val marker: String,
            val text: String,
            val markerColor: JBColor,
            val linkText: String? = null,
            val onClick: (() -> Unit)? = null,
        )

        private val analyzeButton: JButton =
            JButton("Analyze project & fix missing dependencies").apply {
                toolTipText =
                    "Scans Java sources, searches Maven repositories, updates pom.xml, downloads artifacts, and reloads the IDE model."
                icon = AllIcons.Actions.Execute
                horizontalTextPosition = SwingConstants.RIGHT
                iconTextGap = JBUI.scale(8)
                margin = JBUI.insets(10, 20, 10, 20)
                font = font.deriveFont(Font.BOLD, font.size2D + 1f)
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                isFocusable = true
                // Theme-aware primary action for both light and dark IDE schemes.
                putClientProperty("JButton.buttonType", "primary")
                putClientProperty("Button.arc", true)
                addActionListener { scanAndResolve() }
            }

        private val statusLabel: JBLabel =
            JBLabel(
                "<html><body style=\"width:280px\">Ready when you are. Use the <b>Analyze project</b> button above to scan this project.</body></html>",
            ).apply {
                foreground = UIUtil.getContextHelpForeground()
                setCopyable(true)
            }
        private val useMavenSettingsXmlCheckbox =
            JBCheckBox("Use Maven settings.xml configured in IntelliJ IDEA").apply {
                isFocusable = false
                toolTipText = "Use IntelliJ Maven user/global settings.xml for dependency resolution."
                isSelected = DemoPluginProjectSettings.getInstance(project).state.useLocalSettingsXml
                addActionListener {
                    DemoPluginProjectSettings.getInstance(project).state.useLocalSettingsXml = isSelected
                    refreshResolutionModeBadge()
                    refreshProjectSummary()
                }
            }
        private val useMavenSettingsXmlHelp =
            JBLabel("Keep this option unchecked unless you are using private artifact repositories such as JFrog or Nexus").apply {
                foreground = UIUtil.getContextHelpForeground()
            }
        private val resolutionModeBadge =
            JBLabel().apply {
                foreground = ACCENT_COLOR
                border = JBUI.Borders.empty(2, 0, 2, 0)
            }

        private val summaryVersion = AtomicInteger(0)
        @Volatile
        private var lastSeenPsiModificationCount: Long = -1L
        @Volatile
        private var latestUnresolvedClassIssues: List<UnresolvedClassIssue> = emptyList()
        @Volatile
        private var latestAnalysisReport: AnalysisReport? = null
        @Volatile
        private var networkFailureDetectedDuringSearch: Boolean = false
        @Volatile
        private var proxyFailureDetectedDuringSearch: Boolean = false
        private val networkFailureHints = ConcurrentHashMap.newKeySet<String>()
        private var unresolvedIssuesPopup: JBPopup? = null
        private var analysisReportPopup: JBPopup? = null
        private var analysisReportMinimizedPopup: JBPopup? = null
        private var analysisReportMinimized: Boolean = false
        private var analysisReportMaximized: Boolean = false
        private val projectStatusAlarm = Alarm(Alarm.ThreadToUse.POOLED_THREAD, project)
        private val pomChangeAlarm = Alarm(Alarm.ThreadToUse.POOLED_THREAD, project)
        private val summaryTitleLabel =
            JBLabel(PROJECT_STATUS_TITLE).apply {
                font = UIUtil.getLabelFont().deriveFont(Font.BOLD)
            }
        private val summaryRowsPanel =
            JBPanel<JBPanel<*>>(VerticalLayout(JBUI.scale(8))).apply {
                isOpaque = false
            }
        private val latestReportLink =
            HyperlinkLabel("View report").apply {
                isVisible = false
                addHyperlinkListener { showAnalysisReport() }
            }

        private val content: JBPanel<JBPanel<*>> = createRootPanel()

        init {
            refreshResolutionModeBadge()
            refreshProjectSummary()
            startProjectStatusPolling()
            registerPomXmlChangeListener()
            registerPomXmlDocumentListener()
        }

        fun getContent(): JBPanel<JBPanel<*>> = content

        private fun createRootPanel(): JBPanel<JBPanel<*>> {
            val main = JBPanel<JBPanel<*>>(VerticalLayout(JBUI.scale(14))).apply {
                isOpaque = true
                background = PANEL_BACKGROUND
                border = JBUI.Borders.empty(16, 20, 20, 20)
            }

            val headline = JPanel(BorderLayout(JBUI.scale(12), 0)).apply { isOpaque = false }
            headline.add(
                JBLabel(IconUtil.scale(AllIcons.Toolwindows.ToolWindowPalette, null, 1.75f)),
                BorderLayout.WEST,
            )
            val titles = JPanel(VerticalLayout(JBUI.scale(4))).apply { isOpaque = false }
            titles.add(
                JBLabel("AutoDeps").apply {
                    font = UIUtil.getLabelFont().deriveFont(Font.BOLD, UIUtil.getLabelFont().size2D - 1f)
                    foreground = ACCENT_COLOR
                },
            )
            titles.add(
                JBLabel("Automatic Java Dependency Resolver").apply {
                    font = UIUtil.getLabelFont().deriveFont(Font.BOLD, UIUtil.getLabelFont().size2D + 6f)
                },
            )
            /*titles.add(
                JBLabel(
                    "<html><body style=\"width:280px\">Scans sources, searches Maven repositories, updates " +
                        "<code>pom.xml</code>, downloads artifacts, then syncs the IDE model.</body></html>",
                ).apply { foreground = UIUtil.getContextHelpForeground() },
            )*/
            headline.add(titles, BorderLayout.CENTER)
            main.add(headline)

            val buttonRow = JPanel().apply {
                layout = BoxLayout(this, BoxLayout.X_AXIS)
                isOpaque = false
                add(Box.createHorizontalGlue())
                analyzeButton.maximumSize = Dimension(
                    Short.MAX_VALUE.toInt(),
                    analyzeButton.preferredSize.height + JBUI.scale(4),
                )
                analyzeButton.alignmentX = JPanel.CENTER_ALIGNMENT
                add(analyzeButton)
                add(Box.createHorizontalGlue())
            }
            main.add(buttonRow)
            main.add(
                JPanel(VerticalLayout(JBUI.scale(2))).apply {
                    isOpaque = false
                    border = JBUI.Borders.empty(0, 0, 2, 0)
                    add(useMavenSettingsXmlCheckbox)
                    add(useMavenSettingsXmlHelp)
                    add(resolutionModeBadge)
                },
            )

            main.add(
                JBLabel("What it does").apply {
                    font = UIUtil.getLabelFont().deriveFont(Font.BOLD)
                    border = JBUI.Borders.empty(JBUI.scale(10), 0, JBUI.scale(4), 0)
                },
            )
            main.add(
                featureRow(
                    AllIcons.FileTypes.Java,
                    "Resolve missing imports",
                    "Finds unresolved Java import statements across project sources (including test roots when enabled in settings).",
                ),
            )
            main.add(
                featureRow(
                    AllIcons.FileTypes.Xml,
                    "Keep pom.xml in sync",
                    "Adds matching Maven coordinates to your POM when dependencies are missing.",
                ),
            )
            main.add(
                featureRow(
                    AllIcons.Nodes.PpLib,
                    "Download & reload",
                    "Runs a dependency resolve, refreshes the IntelliJ Maven model, then builds so indexes catch up.",
                ),
            )

            val summaryPanel = JBPanel<JBPanel<*>>(BorderLayout()).apply {
                border = JBUI.Borders.compound(
                    JBUI.Borders.empty(10, 12, 12, 12),
                    JBUI.Borders.customLine(BORDER_COLOR, 1),
                )
                isOpaque = true
                background = SECTION_BACKGROUND
                val summaryContent = JPanel(VerticalLayout(JBUI.scale(8))).apply { isOpaque = false }
                summaryContent.add(summaryTitleLabel)
                summaryContent.add(summaryRowsPanel)
                summaryContent.add(latestReportLink)
                add(summaryContent, BorderLayout.CENTER)
            }
            main.add(summaryPanel)

            val settingsLink = HyperlinkLabel("Configure repositories & automation").apply {
                addHyperlinkListener {
                    ShowSettingsUtil.getInstance().showSettingsDialog(project, "org.elwit.demo.project.settings")
                    val current = DemoPluginProjectSettings.getInstance(project).state.useLocalSettingsXml
                    useMavenSettingsXmlCheckbox.isSelected = current
                    refreshResolutionModeBadge()
                }
            }
            main.add(settingsLink)

            main.add(
                JBLabel("<html><small>Network: searches use configured repository sources and collect no analytics.</small></html>").apply {
                    foreground = UIUtil.getContextHelpForeground()
                    border = JBUI.Borders.empty(JBUI.scale(8), 0, 0, 0)
                },
            )

            val root = JBPanel<JBPanel<*>>(BorderLayout()).apply {
                isOpaque = true
                background = PANEL_BACKGROUND
            }
            root.add(
                JBScrollPane(main).apply {
                    border = JBUI.Borders.empty()
                    background = PANEL_BACKGROUND
                    viewport.background = PANEL_BACKGROUND
                    horizontalScrollBarPolicy = JBScrollPane.HORIZONTAL_SCROLLBAR_NEVER
                    verticalScrollBarPolicy = JBScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
                },
                BorderLayout.CENTER,
            )
            return root
        }

        private fun featureRow(icon: Icon, title: String, description: String): JPanel {
            val row = JPanel(BorderLayout(JBUI.scale(10), 0)).apply { isOpaque = false }
            row.add(
                JBLabel(icon).apply {
                    verticalAlignment = SwingConstants.TOP
                    border = JBUI.Borders.empty(2, 0, 0, 0)
                },
                BorderLayout.WEST,
            )
            val textCol = JPanel(VerticalLayout(JBUI.scale(2))).apply { isOpaque = false }
            textCol.add(JBLabel(title).apply { font = UIUtil.getLabelFont().deriveFont(Font.BOLD) })
            textCol.add(
                JBLabel("<html><body style=\"width:220px\">${htmlEscape(description)}</body></html>").apply {
                    foreground = UIUtil.getContextHelpForeground()
                },
            )
            row.add(textCol, BorderLayout.CENTER)
            return row
        }

        private fun refreshResolutionModeBadge() {
            val useSettingsXml = DemoPluginProjectSettings.getInstance(project).state.useLocalSettingsXml
            resolutionModeBadge.text = if (useSettingsXml) {
                "Resolution mode: IntelliJ Maven settings.xml"
            } else {
                "Resolution mode: Default plugin repositories"
            }
        }

        private fun refreshProjectSummary() {
            val version = summaryVersion.incrementAndGet()
            updateSummaryCard(
                PROJECT_STATUS_TITLE,
                listOf(summaryInfoRow("Checking current project state...")),
            )
            ApplicationManager.getApplication().executeOnPooledThread {
                if (project.isDisposed || version != summaryVersion.get()) return@executeOnPooledThread
                if (DumbService.isDumb(project)) {
                    showIndexingStatusAndRefreshWhenSmart()
                    return@executeOnPooledThread
                }
                try {
                    val indicator = EmptyProgressIndicator()
                    val unresolvedImportLocations = findUnresolvedImportLocations(project, indicator, reportSteps = false)
                    val unresolvedImportCount = unresolvedImportLocations.map { it.fqName }.distinct().size
                    val hasPom = findPomXmlFiles(project).isNotEmpty()
                    syncLatestAnalysisReportWithCurrentState(unresolvedImportLocations.map { it.fqName }.toSet(), hasPom)
                    latestUnresolvedClassIssues = buildUnresolvedClassIssues(unresolvedImportLocations)
                    val affectedFileCount = latestUnresolvedClassIssues.size
                    lastSeenPsiModificationCount = PsiModificationTracker.getInstance(project).modificationCount
                    if (project.isDisposed || version != summaryVersion.get()) return@executeOnPooledThread
                    val rows =
                        if (unresolvedImportCount == 0) {
                            buildList {
                                add(summarySuccessRow("No unresolved imports currently detected"))
                                add(summaryInfoRow("Auto Refresh Enabled"))
                                latestAnalysisReport?.let {
                                    add(summaryInfoRow("Latest dependency report is available", "View report") { showAnalysisReport() })
                                }
                            }
                        } else {
                            buildList {
                                add(
                                    summaryErrorRow(
                                        "${formatUnresolvedImportFileCounts(unresolvedImportCount, affectedFileCount)} currently detected",
                                        affectedFilesLinkText(unresolvedImportCount, affectedFileCount),
                                    ) { showUnresolvedIssues() },
                                )
                                if (!hasPom) {
                                    add(summaryInfoRow("No pom.xml found in this project"))
                                }
                                latestAnalysisReport?.let {
                                    add(summaryInfoRow("Latest dependency analysis is available", "View report") { showAnalysisReport() })
                                }
                            }
                        }
                    updateSummaryCard(PROJECT_STATUS_TITLE, rows)
                } catch (_: IndexNotReadyException) {
                    showIndexingStatusAndRefreshWhenSmart()
                }
            }
        }

        private fun syncLatestAnalysisReportWithCurrentState(
            unresolvedImportNames: Set<String>,
            hasPom: Boolean,
        ) {
            val report = latestAnalysisReport ?: return
            val declaredDependencyKeysByPom = if (hasPom) readDeclaredDependencyKeysByPomFiles() else emptyMap()
            val updatedRows = report.rows.map { row ->
                val addedToPom = row.dependency?.let { dependency ->
                    isDependencyDeclaredInAllTargetPoms(dependency, row.targetPomPaths, declaredDependencyKeysByPom)
                } ?: row.addedToPom
                row.copy(
                    addedToPom = addedToPom,
                    stillUnresolved = row.unresolvedApis.any { it in unresolvedImportNames },
                )
            }
            latestAnalysisReport = report.copy(rows = updatedRows)
        }

        private fun groupedReportRows(rows: List<ResolutionReportRow>): List<ResolutionReportRow> {
            if (rows.isEmpty()) return emptyList()
            val grouped = linkedMapOf<String, MutableList<ResolutionReportRow>>()
            for (row in rows) {
                val key = row.dependency?.let { dependency ->
                    "${dependency.groupId}:${dependency.artifactId}:${dependency.version.orEmpty()}"
                } ?: row.unresolvedApis.joinToString("|")
                grouped.getOrPut(key) { mutableListOf() }.add(row)
            }
            return grouped.values.map { bucket ->
                val first = bucket.first()
                val mergedImports = bucket.asSequence()
                    .flatMap { it.unresolvedApis.asSequence() }
                    .distinct()
                    .sorted()
                    .toList()
                first.copy(
                    unresolvedApi = mergedImports.joinToString("\n"),
                    unresolvedApis = mergedImports,
                    targetPomPaths = bucket.asSequence()
                        .flatMap { it.targetPomPaths.asSequence() }
                        .distinct()
                        .sorted()
                        .toList(),
                    addedToPom = bucket.any { it.addedToPom },
                    stillUnresolved = bucket.any { it.stillUnresolved },
                    recommendations = bucket.asSequence()
                        .flatMap { it.recommendations.asSequence() }
                        .distinct()
                        .toList(),
                )
            }.sortedBy { row ->
                row.unresolvedApis.firstOrNull()?.lowercase().orEmpty()
            }
        }

        private fun buildGroupedAnalysisRows(
            unresolvedImportNames: List<String>,
            importToDependency: Map<String, MavenDependency>,
            importToPomPaths: Map<String, Set<String>>,
            declaredDependencyKeysByPom: Map<String, Set<String>>,
            remainingUnresolvedImports: Set<String>,
            recommendationsByImport: Map<String, List<String>> = emptyMap(),
        ): List<ResolutionReportRow> {
            val rows = unresolvedImportNames.map { unresolvedApi ->
                val dependency = importToDependency[unresolvedApi]
                val targetPomPaths = importToPomPaths[unresolvedApi].orEmpty().sorted()
                val recommendations = recommendationsByImport[unresolvedApi].orEmpty()
                ResolutionReportRow(
                    unresolvedApi = unresolvedApi,
                    targetPomPaths = targetPomPaths,
                    dependency = dependency,
                    addedToPom = dependency?.let { isDependencyDeclaredInAllTargetPoms(it, targetPomPaths, declaredDependencyKeysByPom) } == true,
                    stillUnresolved = unresolvedApi in remainingUnresolvedImports,
                    recommendations = if (dependency == null) {
                        listOf(NO_MATCHING_DEPENDENCY_RECOMMENDATION) + recommendations
                    } else {
                        recommendations
                    },
                )
            }
            return groupedReportRows(rows)
        }

        private fun readDeclaredDependencyKeysFromPom(): Set<String> {
            return readDeclaredDependencyKeysByPomFiles().values.flatten().toSet()
        }

        private fun showIndexingStatusAndRefreshWhenSmart() {
            updateSummaryCard(
                PROJECT_STATUS_TITLE,
                listOf(
                    summaryInfoRow("Project indexing is in progress"),
                    summaryInfoRow("Status will refresh automatically when indexing finishes"),
                ),
            )
            DumbService.getInstance(project).runWhenSmart {
                if (!project.isDisposed) refreshProjectSummary()
            }
        }

        private fun startProjectStatusPolling() {
            scheduleProjectStatusPolling()
        }

        private fun registerPomXmlChangeListener() {
            val connection = project.messageBus.connect(project)
            connection.subscribe(
                VirtualFileManager.VFS_CHANGES,
                object : BulkFileListener {
                    override fun after(events: List<VFileEvent>) {
                        if (project.isDisposed) return
                        val pomChanged = events.any { event ->
                            isPomXmlPath(event.path)
                        }
                        if (!pomChanged) return
                        schedulePomXmlRefresh()
                    }
                },
            )
        }

        private fun registerPomXmlDocumentListener() {
            EditorFactory.getInstance().eventMulticaster.addDocumentListener(
                object : DocumentListener {
                    override fun documentChanged(event: DocumentEvent) {
                        if (project.isDisposed) return
                        val file = FileDocumentManager.getInstance().getFile(event.document) ?: return
                        if (!isPomXmlPath(file.path)) return
                        schedulePomXmlRefresh()
                    }
                },
                project,
            )
        }

        private fun schedulePomXmlRefresh() {
            pomChangeAlarm.cancelAllRequests()
            pomChangeAlarm.addRequest(
                { refreshMavenAndUnresolvedImportsAfterPomChange() },
                700,
            )
        }

        private fun refreshMavenAndUnresolvedImportsAfterPomChange() {
            if (project.isDisposed || !analyzeButton.isEnabled) return
            saveUnsavedPomDocuments()
            val manager = MavenProjectsManager.getInstance(project)
            val classpathBaseline = currentClasspathModificationCount(project)
            requestMavenProjectRefresh(manager)
            val reloadResult = awaitMavenReload(project, manager, classpathBaseline, waitedForSync = true)
            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed) return@invokeLater
                refreshProjectSummary()
                if (!reloadResult.classpathReady) {
                    updateStatus("Detected pom.xml changes. Maven refresh is still in progress; status will update automatically.")
                }
            }
        }

        private fun saveUnsavedPomDocuments() {
            ApplicationManager.getApplication().invokeAndWait(
                {
                    if (project.isDisposed) return@invokeAndWait
                    val fileDocumentManager = FileDocumentManager.getInstance()
                    fileDocumentManager.unsavedDocuments.forEach { document ->
                        val file = fileDocumentManager.getFile(document) ?: return@forEach
                        if (isPomXmlPath(file.path)) {
                            fileDocumentManager.saveDocument(document)
                        }
                    }
                },
                ModalityState.defaultModalityState(),
            )
        }

        private fun scheduleProjectStatusPolling(delayMs: Int = 2500) {
            if (project.isDisposed) return
            projectStatusAlarm.addRequest(
                {
                    try {
                        refreshProjectSummaryIfNeeded()
                    } finally {
                        scheduleProjectStatusPolling()
                    }
                },
                delayMs,
            )
        }

        private fun refreshProjectSummaryIfNeeded() {
            if (project.isDisposed || !analyzeButton.isEnabled) return
            val modificationCount = ReadAction.compute<Long, RuntimeException> {
                PsiModificationTracker.getInstance(project).modificationCount
            }
            if (modificationCount == lastSeenPsiModificationCount) return
            refreshProjectSummary()
        }

        private fun showUnresolvedIssues() {
            val issues = latestUnresolvedClassIssues
            if (issues.isEmpty()) return
            val unresolvedImportCount = issues.sumOf { it.unresolvedImports.size }

            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed) return@invokeLater
                unresolvedIssuesPopup?.cancel()
                val content = JBPanel<JBPanel<*>>(VerticalLayout(JBUI.scale(8))).apply {
                    border = JBUI.Borders.empty(10)
                    background = SECTION_BACKGROUND
                    isOpaque = true
                    issues.forEach { issue ->
                        add(createIssueLinkRow(issue))
                    }
                }
                unresolvedIssuesPopup = JBPopupFactory.getInstance()
                    .createComponentPopupBuilder(content, null)
                    .setRequestFocus(true)
                    .setFocusable(true)
                    .setCancelOnClickOutside(true)
                    .setCancelOnOtherWindowOpen(true)
                    .setTitle(affectedFilesPopupTitle(unresolvedImportCount, issues.size))
                    .createPopup()
                unresolvedIssuesPopup?.showInFocusCenter()
            }
        }

        private fun createIssueLinkRow(issue: UnresolvedClassIssue): JPanel =
            JPanel(VerticalLayout(JBUI.scale(2))).apply {
                isOpaque = false
                add(
                    HyperlinkLabel(issue.ownerDisplayPath).apply {
                        addHyperlinkListener { openClassIssue(issue) }
                    },
                )
                issue.unresolvedImports.forEach { unresolvedImport ->
                    add(
                        JBLabel("Unresolved import: $unresolvedImport").apply {
                            foreground = UIUtil.getContextHelpForeground()
                        },
                    )
                }
            }

        private fun openClassIssue(issue: UnresolvedClassIssue) {
            unresolvedIssuesPopup?.cancel()
            OpenFileDescriptor(project, issue.ownerFile).navigate(true)
        }

        private fun showAnalysisReport() {
            val report = latestAnalysisReport ?: return
            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed) return@invokeLater
                if (analysisReportMinimized) {
                    analysisReportPopup?.cancel()
                    showMinimizedAnalysisReportIcon()
                    return@invokeLater
                }
                analysisReportMinimizedPopup?.cancel()
                analysisReportPopup?.cancel()
                val popupSize = calculateAnalysisReportPopupSize(
                    minimized = analysisReportMinimized,
                    maximized = analysisReportMaximized,
                )
                val content = JBPanel<JBPanel<*>>(VerticalLayout(JBUI.scale(10))).apply {
                    border = JBUI.Borders.empty(10)
                    background = SECTION_BACKGROUND
                    isOpaque = true
                    add(createAnalysisReportHeader())
                    if (!analysisReportMinimized) {
                        add(createAnalysisReportTable(report, popupSize))
                    }
                    add(
                        JBLabel(
                            if (report.downloadsOk) {
                                "Maven resolution status: completed successfully"
                            } else {
                                "Maven resolution status: reported issues"
                            },
                        ).apply {
                            foreground = UIUtil.getContextHelpForeground()
                        },
                    )
                    add(createAnalysisReportFooter(report))
                }
                analysisReportPopup = JBPopupFactory.getInstance()
                    .createComponentPopupBuilder(
                        JBScrollPane(content).apply {
                            border = JBUI.Borders.empty()
                            preferredSize = popupSize
                            horizontalScrollBarPolicy = JBScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED
                        },
                        null,
                    )
                    .setRequestFocus(true)
                    .setFocusable(true)
                    .setCancelOnClickOutside(true)
                    .setCancelOnOtherWindowOpen(true)
                    .setMovable(true)
                    .setResizable(true)
                    .setTitle("Resolution Report")
                    .createPopup()
                analysisReportPopup?.showInFocusCenter()
            }
        }

        private fun showMinimizedAnalysisReportIcon() {
            analysisReportMinimizedPopup?.cancel()
            val minimizedIcon = JButton(AllIcons.Toolwindows.ToolWindowPalette).apply {
                isFocusable = false
                toolTipText = "Restore Resolution Report"
                putClientProperty("JButton.buttonType", "small")
                margin = JBUI.insets(4, 4, 4, 4)
                addActionListener {
                    analysisReportMinimized = false
                    showAnalysisReport()
                }
            }
            val minimizedContainer = JPanel(BorderLayout()).apply {
                isOpaque = true
                background = SECTION_BACKGROUND
                border = JBUI.Borders.customLine(BORDER_COLOR, 1)
                add(minimizedIcon, BorderLayout.CENTER)
            }
            val popup = JBPopupFactory.getInstance()
                .createComponentPopupBuilder(minimizedContainer, null)
                .setRequestFocus(false)
                .setFocusable(false)
                .setCancelOnClickOutside(false)
                .setCancelOnOtherWindowOpen(false)
                .setMovable(false)
                .setResizable(false)
                .setTitle("Resolution Report")
                .createPopup()
            analysisReportMinimizedPopup = popup

            val frame = WindowManager.getInstance().getFrame(project)
            val rootPane = frame?.rootPane
            val layeredPane = rootPane?.layeredPane
            if (layeredPane == null) {
                popup.showInFocusCenter()
                return
            }

            val preferred = minimizedContainer.preferredSize
            val paddingX = JBUI.scale(20)
            val paddingY = JBUI.scale(16)
            val x = (layeredPane.width - preferred.width - paddingX).coerceAtLeast(JBUI.scale(8))
            val y = (layeredPane.height - preferred.height - paddingY).coerceAtLeast(JBUI.scale(8))
            popup.show(RelativePoint(layeredPane, Point(x, y)))
        }

        private fun createAnalysisReportHeader(): JPanel =
            JPanel(BorderLayout()).apply {
                isOpaque = false
                border = JBUI.Borders.empty(0, 0, 2, 0)
                add(
                    JBLabel("Resolution Report").apply {
                        font = UIUtil.getLabelFont().deriveFont(Font.BOLD)
                    },
                    BorderLayout.WEST,
                )
                val actions = JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.X_AXIS)
                    isOpaque = false
                    add(
                        createReportWindowControlButton(
                            symbol = if (analysisReportMinimized) "\u25A3" else "\u2013",
                            tooltip = if (analysisReportMinimized) "Restore" else "Minimize",
                        ) {
                            analysisReportMinimized = !analysisReportMinimized
                            showAnalysisReport()
                        },
                    )
                    add(Box.createHorizontalStrut(JBUI.scale(4)))
                    add(
                        createReportWindowControlButton(
                            symbol = if (analysisReportMaximized) "\u2752" else "\u25A1",
                            tooltip = if (analysisReportMaximized) "Restore size" else "Maximize",
                        ) {
                            analysisReportMaximized = !analysisReportMaximized
                            if (analysisReportMaximized) {
                                analysisReportMinimized = false
                            }
                            showAnalysisReport()
                        },
                    )
                    add(Box.createHorizontalStrut(JBUI.scale(4)))
                    add(
                        createReportWindowControlButton(
                            symbol = "\u2715",
                            tooltip = "Close",
                        ) {
                            analysisReportMinimized = false
                            analysisReportMinimizedPopup?.cancel()
                            analysisReportPopup?.cancel()
                        },
                    )
                }
                add(actions, BorderLayout.EAST)
            }

        private fun createReportWindowControlButton(symbol: String, tooltip: String, onClick: () -> Unit): JButton =
            JButton(symbol).apply {
                isFocusable = false
                putClientProperty("JButton.buttonType", "small")
                toolTipText = tooltip
                horizontalAlignment = SwingConstants.CENTER
                font = font.deriveFont(Font.BOLD, font.size2D + 1f)
                preferredSize = Dimension(JBUI.scale(28), JBUI.scale(24))
                margin = JBUI.insets(0, 0, 0, 0)
                addActionListener { onClick.invoke() }
            }

        private fun createAnalysisReportFooter(report: AnalysisReport): JPanel =
            JPanel().apply {
                layout = BoxLayout(this, BoxLayout.X_AXIS)
                isOpaque = false
                border = JBUI.Borders.empty(8, 8, 8, 8)
                add(Box.createHorizontalGlue())
                add(
                    JButton("Export to Excel", AllIcons.ToolbarDecorator.Export).apply {
                        isFocusable = false
                        margin = JBUI.insets(6, 12, 6, 12)
                        addActionListener { exportAnalysisReportToExcel(report) }
                    },
                )
            }

        private fun exportAnalysisReportToExcel(report: AnalysisReport) {
            val chooser = JFileChooser(project.basePath ?: System.getProperty("user.home")).apply {
                dialogTitle = "Export Resolution Report"
                fileFilter = FileNameExtensionFilter("Excel Workbook (*.xlsx)", "xlsx")
                isAcceptAllFileFilterUsed = false
                val timestamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now())
                selectedFile = File("resolution-report-$timestamp.xlsx")
            }
            val option = chooser.showSaveDialog(WindowManager.getInstance().getFrame(project))
            if (option != JFileChooser.APPROVE_OPTION) return
            val chosen = chooser.selectedFile ?: return
            val targetFile = if (chosen.name.endsWith(".xlsx", ignoreCase = true)) chosen else File("${chosen.absolutePath}.xlsx")
            ApplicationManager.getApplication().executeOnPooledThread {
                try {
                    XSSFWorkbook().use { workbook ->
                        val sheet = workbook.createSheet("Resolution Report")
                        val header = sheet.createRow(0)
                        header.createCell(0).setCellValue("Unresolved API")
                        header.createCell(1).setCellValue("Target Module/POM")
                        header.createCell(2).setCellValue("Dependency")
                        header.createCell(3).setCellValue("Added")
                        header.createCell(4).setCellValue("Status")
                        header.createCell(5).setCellValue("Recommendations")
                        groupedReportRows(report.rows).forEachIndexed { idx, row ->
                            val dataRow = sheet.createRow(idx + 1)
                            dataRow.createCell(0).setCellValue(row.unresolvedApi)
                            dataRow.createCell(1).setCellValue(formatTargetPomPaths(row.targetPomPaths).replace('\n', ' '))
                            dataRow.createCell(2).setCellValue(
                                row.dependency?.let(::formatDependency) ?: "No matching dependency found",
                            )
                            dataRow.createCell(3).setCellValue(if (row.addedToPom) "Yes" else "No")
                            dataRow.createCell(4).setCellValue(if (row.stillUnresolved) "Still unresolved" else "Resolved")
                            dataRow.createCell(5).setCellValue(row.recommendations.joinToString(" | "))
                        }
                        for (col in 0..5) {
                            sheet.autoSizeColumn(col)
                            sheet.setColumnWidth(col, minOf(sheet.getColumnWidth(col) + 700, 35 * 256))
                        }
                        FileOutputStream(targetFile).use { output ->
                            workbook.write(output)
                        }
                    }
                    ApplicationManager.getApplication().invokeLater {
                        if (!project.isDisposed) {
                            Messages.showInfoMessage(
                                project,
                                "Resolution report exported to:\n${targetFile.absolutePath}",
                                "Export Complete",
                            )
                        }
                    }
                } catch (ex: Exception) {
                    ApplicationManager.getApplication().invokeLater {
                        if (!project.isDisposed) {
                            Messages.showErrorDialog(
                                project,
                                "Failed to export resolution report:\n${ex.message ?: "Unknown error"}",
                                "Export Failed",
                            )
                        }
                    }
                }
            }
        }

        private fun calculateAnalysisReportPopupSize(minimized: Boolean, maximized: Boolean): Dimension {
            if (minimized) {
                return Dimension(JBUI.scale(560), JBUI.scale(220))
            }
            val minWidth = JBUI.scale(520)
            val minHeight = JBUI.scale(320)
            val maxWidth = JBUI.scale(1200)
            val maxHeight = JBUI.scale(820)
            val fallback = Dimension(JBUI.scale(760), JBUI.scale(500))
            val frameSize = WindowManager.getInstance().getFrame(project)?.size
            val screenSize = runCatching { Toolkit.getDefaultToolkit().screenSize }.getOrNull()
            val base = frameSize ?: screenSize ?: return fallback

            val widthRatio = if (maximized) 0.9 else 0.72
            val heightRatio = if (maximized) 0.82 else 0.62
            val width = (base.width * widthRatio).toInt().coerceIn(minWidth, maxWidth)
            val height = (base.height * heightRatio).toInt().coerceIn(minHeight, maxHeight)
            return Dimension(width, height)
        }

        private fun createAnalysisReportTable(report: AnalysisReport, popupSize: Dimension): JBScrollPane {
            val mutableRows = groupedReportRows(report.rows).map { it.copy() }.toMutableList()
            val model = object : DefaultTableModel(
                arrayOf("Unresolved Imports", "Target Module/POM", "Dependency", "Added", "Status", "Recommendations", "Action"),
                0,
            ) {
                override fun isCellEditable(row: Int, column: Int): Boolean =
                    column == 6 && canActOnReportRow(mutableRows[row])
            }
            mutableRows.forEach { row ->
                model.addRow(
                    arrayOf(
                        row.unresolvedApi,
                        formatTargetPomPaths(row.targetPomPaths),
                        row.dependency?.let(::formatDependency) ?: "No matching dependency found",
                        if (row.addedToPom) "Yes" else "No",
                        if (row.stillUnresolved) "Still unresolved" else "Resolved",
                        row.recommendations.joinToString("\n"),
                        actionLabelForReportRow(row),
                    ),
                )
            }
            val table = JBTable(model).apply {
                autoCreateRowSorter = true
                fillsViewportHeight = true
                rowHeight = JBUI.scale(26)
                rowMargin = JBUI.scale(2)
                autoResizeMode = JTable.AUTO_RESIZE_OFF
            }
            val multilineRenderer = object : TableCellRenderer {
                override fun getTableCellRendererComponent(
                    table: JTable,
                    value: Any?,
                    isSelected: Boolean,
                    hasFocus: Boolean,
                    row: Int,
                    column: Int,
                ): java.awt.Component =
                    JTextArea(value?.toString().orEmpty()).apply {
                        lineWrap = true
                        wrapStyleWord = true
                        isEditable = false
                        isOpaque = true
                        border = JBUI.Borders.empty(6, 8, 6, 8)
                        font = table.font
                        foreground = if (isSelected) table.selectionForeground else table.foreground
                        background = if (isSelected) table.selectionBackground else table.background
                    }
            }
            table.columnModel.getColumn(0).cellRenderer = multilineRenderer
            table.columnModel.getColumn(1).cellRenderer = multilineRenderer
            table.columnModel.getColumn(5).cellRenderer = multilineRenderer
            table.columnModel.getColumn(1).preferredWidth = JBUI.scale(300)
            table.columnModel.getColumn(5).preferredWidth = JBUI.scale(460)
            table.columnModel.getColumn(6).preferredWidth = JBUI.scale(90)
            table.columnModel.getColumn(6).maxWidth = JBUI.scale(110)
            table.columnModel.getColumn(6).cellRenderer = object : TableCellRenderer {
                private val button = JButton()
                private val wrapper = JPanel(FlowLayout(FlowLayout.CENTER, 0, 0))

                init {
                    wrapper.isOpaque = true
                    wrapper.border = JBUI.Borders.empty(1, 0, 1, 0)
                }

                override fun getTableCellRendererComponent(
                    table: JTable,
                    value: Any?,
                    isSelected: Boolean,
                    hasFocus: Boolean,
                    row: Int,
                    column: Int,
                ): java.awt.Component {
                    val label = value?.toString().orEmpty()
                    configureReportActionButton(button, label)
                    wrapper.removeAll()
                    wrapper.add(button)
                    wrapper.background = if (isSelected) table.selectionBackground else table.background
                    return wrapper
                }
            }
            table.columnModel.getColumn(6).cellEditor = object : AbstractCellEditor(), TableCellEditor {
                private val button = JButton()
                private val wrapper = JPanel(FlowLayout(FlowLayout.CENTER, 0, 0))
                private var currentViewRow = -1

                init {
                    wrapper.isOpaque = true
                    wrapper.border = JBUI.Borders.empty(1, 0, 1, 0)
                    wrapper.add(button)
                    button.addActionListener {
                        val viewRow = currentViewRow
                        fireEditingStopped()
                        if (viewRow < 0) return@addActionListener
                        val modelRow = table.convertRowIndexToModel(viewRow)
                        toggleDependencyFromReportRow(modelRow, mutableRows, model, report)
                    }
                }

                override fun getCellEditorValue(): Any = button.text

                override fun getTableCellEditorComponent(
                    table: JTable,
                    value: Any?,
                    isSelected: Boolean,
                    row: Int,
                    column: Int,
                ): java.awt.Component {
                    currentViewRow = row
                    val label = value?.toString().orEmpty()
                    configureReportActionButton(button, label)
                    wrapper.background = table.selectionBackground
                    return wrapper
                }
            }
            val multilineColumns = intArrayOf(0, 1, 5, 6)
            table.addComponentListener(
                object : ComponentAdapter() {
                    override fun componentResized(e: ComponentEvent?) {
                        adjustReportColumnWidths(table)
                        refreshMultilineRowHeights(table, multilineColumns)
                    }
                },
            )
            model.addTableModelListener {
                adjustReportColumnWidths(table)
                refreshMultilineRowHeights(table, multilineColumns)
            }
            ApplicationManager.getApplication().invokeLater {
                if (!project.isDisposed) {
                    adjustReportColumnWidths(table)
                    refreshMultilineRowHeights(table, multilineColumns)
                }
            }
            return JBScrollPane(table).apply {
                border = JBUI.Borders.empty()
                val tableWidth = (popupSize.width - JBUI.scale(36)).coerceAtLeast(JBUI.scale(480))
                val tableHeight = (popupSize.height * 0.72).toInt().coerceAtLeast(JBUI.scale(220))
                preferredSize = Dimension(tableWidth, tableHeight)
                horizontalScrollBarPolicy = JBScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED
                verticalScrollBarPolicy = JBScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
            }
        }

        private fun configureReportActionButton(button: JButton, label: String) {
            button.text = label
            button.isEnabled = label.isNotBlank()
            button.margin = JBUI.insets(2, 8)
            button.minimumSize = button.preferredSize
            button.maximumSize = button.preferredSize
            button.putClientProperty("JButton.buttonType", "small")
        }

        private fun refreshMultilineRowHeights(table: JTable, multilineColumns: IntArray) {
            val minHeight = JBUI.scale(26)
            for (row in 0 until table.rowCount) {
                var maxHeight = minHeight
                for (column in multilineColumns) {
                    if (column >= table.columnCount) continue
                    val renderer = table.getCellRenderer(row, column)
                    val rendererComponent = table.prepareRenderer(renderer, row, column)
                    val columnWidth = table.columnModel.getColumn(column).width
                    if (rendererComponent is JTextArea) {
                        rendererComponent.setSize(columnWidth, Int.MAX_VALUE)
                    }
                    maxHeight = maxOf(maxHeight, rendererComponent.preferredSize.height)
                }
                if (table.getRowHeight(row) != maxHeight) {
                    table.setRowHeight(row, maxHeight)
                }
            }
        }

        private fun adjustReportColumnWidths(table: JTable) {
            if (table.columnCount == 0) return
            val fm = table.getFontMetrics(table.font)
            val headerFm = table.tableHeader.getFontMetrics(table.tableHeader.font)
            val horizontalPadding = JBUI.scale(24)
            val maxWidths = intArrayOf(
                JBUI.scale(520), // Unresolved Imports
                JBUI.scale(420), // Target Module/POM
                JBUI.scale(380), // Dependency
                JBUI.scale(80), // Added
                JBUI.scale(150), // Status
                JBUI.scale(620), // Recommendations
                JBUI.scale(110), // Action
            )
            val minWidths = intArrayOf(
                JBUI.scale(260),
                JBUI.scale(240),
                JBUI.scale(210),
                JBUI.scale(70),
                JBUI.scale(120),
                JBUI.scale(280),
                JBUI.scale(90),
            )
            val preferred = IntArray(table.columnCount)
            for (column in 0 until table.columnCount) {
                val headerText = table.columnModel.getColumn(column).headerValue?.toString().orEmpty()
                var width = headerFm.stringWidth(headerText) + horizontalPadding
                for (row in 0 until table.rowCount) {
                    val text = table.getValueAt(row, column)?.toString().orEmpty()
                    val longestLine = text.lineSequence().maxOfOrNull { line -> fm.stringWidth(line) } ?: 0
                    width = maxOf(width, longestLine + horizontalPadding)
                }
                val minWidth = minWidths.getOrElse(column) { JBUI.scale(90) }
                val maxWidth = maxWidths.getOrElse(column) { JBUI.scale(420) }
                preferred[column] = width.coerceIn(minWidth, maxWidth)
            }
            for (column in 0 until table.columnCount) {
                val tableColumn = table.columnModel.getColumn(column)
                tableColumn.minWidth = minWidths.getOrElse(column) { JBUI.scale(70) }
                tableColumn.preferredWidth = preferred[column]
                tableColumn.maxWidth = maxWidths.getOrElse(column) { Int.MAX_VALUE }
            }
        }

        private fun canActOnReportRow(row: ResolutionReportRow): Boolean =
            row.dependency != null

        private fun actionLabelForReportRow(row: ResolutionReportRow): String =
            if (!canActOnReportRow(row)) "" else if (row.addedToPom) "Revert" else "Add"

        private fun updateReportTableRow(model: DefaultTableModel, rowIndex: Int, row: ResolutionReportRow) {
            model.setValueAt(if (row.addedToPom) "Yes" else "No", rowIndex, 3)
            model.setValueAt(if (row.stillUnresolved) "Still unresolved" else "Resolved", rowIndex, 4)
            model.setValueAt(row.recommendations.joinToString("\n"), rowIndex, 5)
            model.setValueAt(actionLabelForReportRow(row), rowIndex, 6)
        }

        private fun toggleDependencyFromReportRow(
            rowIndex: Int,
            rows: MutableList<ResolutionReportRow>,
            model: DefaultTableModel,
            report: AnalysisReport,
        ) {
            val row = rows.getOrNull(rowIndex) ?: return
            val dependency = row.dependency ?: return
            val targetPomFiles = resolvePomFilesForReportRow(row)
            if (targetPomFiles.isEmpty()) {
                updateStatus("Cannot update ${formatDependency(dependency)} because no pom.xml was found.")
                return
            }
            var shouldTriggerPomRefresh = false
            if (row.addedToPom) {
                val removedCount = targetPomFiles.count { pomFile ->
                    removeDependencyFromPom(project, pomFile, dependency)
                }
                if (removedCount == 0) {
                    updateStatus("Dependency ${formatDependency(dependency)} was not found in target pom.xml files.")
                    shouldTriggerPomRefresh = true
                } else {
                    val declaredDependencyKeysByPom = readDeclaredDependencyKeysByPomFiles()
                    row.addedToPom = isDependencyDeclaredInAllTargetPoms(dependency, row.targetPomPaths, declaredDependencyKeysByPom)
                    row.stillUnresolved = true
                    updateReportTableRow(model, rowIndex, row)
                    latestAnalysisReport = AnalysisReport(rows.map { it.copy() }, report.downloadsOk)
                    updateStatus(
                        "Reverted ${formatDependency(dependency)} from $removedCount module pom.xml file(s) for ${row.unresolvedApis.size} import(s).",
                    )
                    shouldTriggerPomRefresh = true
                }
            } else {
                val addedCount = targetPomFiles.sumOf { pomFile ->
                    addDependenciesToPom(project, pomFile, setOf(dependency)).size
                }
                if (addedCount > 0) {
                    FileDocumentManager.getInstance().saveAllDocuments()
                }
                val declaredDependencyKeysByPom = readDeclaredDependencyKeysByPomFiles()
                row.addedToPom = isDependencyDeclaredInAllTargetPoms(dependency, row.targetPomPaths, declaredDependencyKeysByPom)
                if (addedCount == 0 && !row.addedToPom) {
                    updateStatus("Dependency ${formatDependency(dependency)} could not be added to target pom.xml files.")
                    shouldTriggerPomRefresh = true
                } else {
                    row.stillUnresolved = false
                    updateReportTableRow(model, rowIndex, row)
                    latestAnalysisReport = AnalysisReport(rows.map { it.copy() }, report.downloadsOk)
                    updateStatus(
                        "Added ${formatDependency(dependency)} to ${targetPomFiles.size} module pom.xml file(s) for ${row.unresolvedApis.size} import(s).",
                    )
                    shouldTriggerPomRefresh = true
                }
            }
            if (shouldTriggerPomRefresh) {
                schedulePomXmlRefresh()
            }
        }

        private fun formatDependency(dependency: MavenDependency): String =
            buildString {
                append(dependency.groupId)
                append(':')
                append(dependency.artifactId)
                dependency.version?.takeIf { it.isNotBlank() }?.let {
                    append(':')
                    append(it)
                }
                append(" [")
                append(dependency.scope)
                append(']')
            }

        private fun formatTargetPomPaths(targetPomPaths: List<String>): String {
            if (targetPomPaths.isEmpty()) return "Auto-detected project pom.xml"
            val basePath = project.basePath?.let(::normalizePomPath)
            return targetPomPaths.joinToString("\n") { pomPath ->
                val normalizedPomPath = normalizePomPath(pomPath)
                val display = if (basePath.isNullOrBlank()) {
                    normalizedPomPath
                } else {
                    normalizedPomPath.removePrefix(basePath).removePrefix("\\").removePrefix("/")
                }
                if (display.isBlank()) "pom.xml" else display
            }
        }

        private fun updateSummaryCard(title: String, rows: List<SummaryRow>) {
            ApplicationManager.getApplication().invokeLater {
                if (project.isDisposed) return@invokeLater
                summaryTitleLabel.text = title
                summaryRowsPanel.removeAll()
                rows.forEach { row ->
                    summaryRowsPanel.add(createSummaryRow(row))
                }
                val hasInlineViewReport = rows.any { it.linkText == "View report" && it.onClick != null }
                latestReportLink.isVisible = latestAnalysisReport != null && !hasInlineViewReport
                summaryRowsPanel.revalidate()
                summaryRowsPanel.repaint()
                latestReportLink.revalidate()
                latestReportLink.repaint()
            }
        }

        private fun createSummaryRow(row: SummaryRow): JPanel =
            JPanel(BorderLayout(JBUI.scale(10), 0)).apply {
                isOpaque = false
                val isReportLink = row.linkText == "View report" && row.onClick != null
                add(
                    if (row.text == "Auto Refresh Enabled") {
                        JBLabel(AllIcons.Actions.Refresh).apply {
                            border = JBUI.Borders.empty(1, 0, 0, 0)
                        }
                    } else {
                        JBLabel(row.marker).apply {
                            font = UIUtil.getLabelFont().deriveFont(Font.BOLD, UIUtil.getLabelFont().size2D + 1f)
                            foreground = row.markerColor
                        }
                    },
                    BorderLayout.WEST,
                )
                val textPanel = JPanel(VerticalLayout(JBUI.scale(4))).apply { isOpaque = false }
                textPanel.add(
                    JBLabel(row.text).apply {
                        font = UIUtil.getLabelFont().deriveFont(Font.BOLD)
                    },
                )
                if (row.linkText != null && row.onClick != null && !isReportLink) {
                    textPanel.add(
                        HyperlinkLabel(row.linkText).apply {
                            addHyperlinkListener { row.onClick.invoke() }
                        },
                    )
                }
                add(textPanel, BorderLayout.CENTER)
                if (isReportLink) {
                    add(
                        HyperlinkLabel(row.linkText).apply {
                            border = JBUI.Borders.empty(0, 8, 0, 0)
                            addHyperlinkListener { row.onClick!!.invoke() }
                        },
                        BorderLayout.EAST,
                    )
                }
            }

        private fun summarySuccessRow(
            text: String,
            linkText: String? = null,
            onClick: (() -> Unit)? = null,
        ): SummaryRow = SummaryRow(CHECK, text, SUCCESS_COLOR, linkText, onClick)

        private fun summaryErrorRow(
            text: String,
            linkText: String? = null,
            onClick: (() -> Unit)? = null,
        ): SummaryRow = SummaryRow(CROSS, text, ERROR_COLOR, linkText, onClick)

        private fun summaryInfoRow(
            text: String,
            linkText: String? = null,
            onClick: (() -> Unit)? = null,
        ): SummaryRow =
            SummaryRow(
                "\u2022",
                text,
                JBColor(UIUtil.getContextHelpForeground(), UIUtil.getContextHelpForeground()),
                linkText,
                onClick,
            )

        private fun formatUnresolvedImportFileCounts(importCount: Int, fileCount: Int): String {
            val importWord = if (importCount == 1) "import" else "imports"
            val fileWord = if (fileCount == 1) "file" else "files"
            return "$importCount unresolved $importWord across $fileCount affected $fileWord"
        }

        private fun affectedFilesLinkText(importCount: Int, fileCount: Int): String {
            val importWord = if (importCount == 1) "import" else "imports"
            val fileWord = if (fileCount == 1) "file" else "files"
            return "View affected files ($fileCount $fileWord, $importCount $importWord)"
        }

        private fun affectedFilesPopupTitle(importCount: Int, fileCount: Int): String {
            val importWord = if (importCount == 1) "import" else "imports"
            val fileWord = if (fileCount == 1) "file" else "files"
            return "Affected Files ($fileCount $fileWord, $importCount $importWord)"
        }

        private fun summaryRowForDependencyCount(count: Int): SummaryRow =
            if (count > 0) {
                summaryErrorRow("$count missing dependencies identified")
            } else {
                summaryInfoRow("No matching dependencies could be identified")
            }

        private fun addNetworkTroubleshootingRows(rows: MutableList<SummaryRow>) {
            if (!networkFailureDetectedDuringSearch) return
            val detail = networkFailureHints.firstOrNull()?.let { " ($it)" }.orEmpty()
            rows += summaryErrorRow("Network or proxy issue detected while searching repositories$detail")
            rows += summaryInfoRow("Configure IntelliJ HTTP proxy for firewall-restricted environments", "Open HTTP Proxy Settings") {
                openHttpProxySettings()
            }
            rows += summaryInfoRow("Configure Maven settings/proxies used by dependency resolution", "Open Maven Settings") {
                openMavenSettings()
            }
        }

        private fun openHttpProxySettings() {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, "HTTP Proxy")
        }

        private fun openMavenSettings() {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, "Maven")
        }

        private fun resetNetworkFailureTracking() {
            networkFailureDetectedDuringSearch = false
            proxyFailureDetectedDuringSearch = false
            networkFailureHints.clear()
        }

        private fun markNetworkFailure(source: String, details: String? = null, responseCode: Int? = null) {
            networkFailureDetectedDuringSearch = true
            if (responseCode == HttpURLConnection.HTTP_PROXY_AUTH || details?.contains("407") == true) {
                proxyFailureDetectedDuringSearch = true
            }
            val normalizedDetails = details.orEmpty().trim()
            val hint = when {
                responseCode == HttpURLConnection.HTTP_PROXY_AUTH -> "$source HTTP 407 Proxy Authentication Required"
                normalizedDetails.contains("proxy", ignoreCase = true) -> "$source proxy error"
                normalizedDetails.contains("timed out", ignoreCase = true) -> "$source timeout"
                normalizedDetails.contains("forbidden", ignoreCase = true) -> "$source access denied"
                normalizedDetails.isNotBlank() -> "$source ${normalizedDetails.take(80)}"
                else -> source
            }
            networkFailureHints += hint
        }

        private fun scanAndResolve() {
            if (DumbService.isDumb(project)) {
                updateStatus("Project indexing is still running. Please wait until indexing finishes, then analyze again.")
                showIndexingStatusAndRefreshWhenSmart()
                return
            }
            resetNetworkFailureTracking()
            analyzeButton.isEnabled = false
            summaryVersion.incrementAndGet()
            updateSummaryCard(
                PROJECT_STATUS_TITLE,
                listOf(summaryInfoRow("Analyzing unresolved imports and missing dependencies...")),
            )
            ProgressManager.getInstance().run(object : Task.Backgroundable(
                project,
                "Analyze Project & Resolve Missing Dependencies",
                false
            ) {
                override fun run(indicator: ProgressIndicator) {
                    try {
                        indicator.isIndeterminate = false
                        val unresolvedImportLocations = findUnresolvedImportLocations(project, indicator, reportSteps = true)
                        latestUnresolvedClassIssues = buildUnresolvedClassIssues(unresolvedImportLocations)
                        val affectedFileCount = latestUnresolvedClassIssues.size
                        val unresolvedImports = unresolvedImportLocations
                            .groupBy { it.fqName }
                            .map { (fqName, locations) ->
                                UnresolvedImport(fqName, locations.all { it.onlyFromTestSources })
                            }
                        val unresolvedImportNames = unresolvedImports.map { it.fqName }.distinct().sorted()
                        val pomFiles = findPomXmlFiles(project)
                        val pomPaths = pomFiles.map { it.path }
                        val importToPomPaths = buildImportToPomPaths(unresolvedImportLocations, pomPaths)
                        val initialImportCount = unresolvedImports.size
                        if (unresolvedImports.isEmpty()) {
                            updateSummaryCard(
                                PROJECT_STATUS_TITLE,
                                listOf(
                                    summarySuccessRow("All imports resolved"),
                                    summarySuccessRow("No missing dependencies detected"),
                                ),
                            )
                            updateStatusMultiline(
                                listOf(
                                    "Analysis completed successfully.",
                                    "${CHECK} No unresolved imports found in Java sources."
                                )
                            )
                            return
                        }

                        syncAnalysisStep(indicator, STEP_3)
                        val resolvedArtifacts = resolveArtifacts(unresolvedImports, indicator)
                        val resolvedDeps = resolvedArtifacts.dependencies
                        updateSummaryCard(
                            PROJECT_STATUS_TITLE,
                            listOf(
                                summaryErrorRow(
                                    "${formatUnresolvedImportFileCounts(initialImportCount, affectedFileCount)} found",
                                    affectedFilesLinkText(initialImportCount, affectedFileCount),
                                ) { showUnresolvedIssues() },
                                summaryRowForDependencyCount(resolvedDeps.size),
                            ),
                        )
                        if (resolvedDeps.isEmpty()) {
                            latestAnalysisReport = AnalysisReport(
                                buildGroupedAnalysisRows(
                                    unresolvedImportNames = unresolvedImportNames,
                                    importToDependency = emptyMap(),
                                    importToPomPaths = importToPomPaths,
                                    declaredDependencyKeysByPom = emptyMap(),
                                    remainingUnresolvedImports = unresolvedImportNames.toSet(),
                                ),
                                downloadsOk = false,
                            )
                            val rows = mutableListOf<SummaryRow>()
                            rows += summaryErrorRow(
                                "${formatUnresolvedImportFileCounts(initialImportCount, affectedFileCount)} still remain",
                                affectedFilesLinkText(initialImportCount, affectedFileCount),
                            ) { showUnresolvedIssues() }
                            rows += summaryInfoRow("No matching dependencies could be identified", "View report") { showAnalysisReport() }
                            addNetworkTroubleshootingRows(rows)
                            updateSummaryCard(
                                PROJECT_STATUS_TITLE,
                                rows,
                            )
                            if (networkFailureDetectedDuringSearch) {
                                val proxyHint = if (proxyFailureDetectedDuringSearch) {
                                    " Proxy authentication appears required."
                                } else {
                                    ""
                                }
                                updateStatus(
                                    "No matching artifacts were found, and network/proxy failures occurred while querying repositories.$proxyHint " +
                                        "Use 'Open HTTP Proxy Settings' and 'Open Maven Settings' in Project Status.",
                                )
                            } else {
                                updateStatus("No matching artifacts were found in Maven repositories for the unresolved imports.")
                            }
                            return
                        }

                        if (pomFiles.isEmpty()) {
                            latestAnalysisReport = AnalysisReport(
                                buildGroupedAnalysisRows(
                                    unresolvedImportNames = unresolvedImportNames,
                                    importToDependency = resolvedArtifacts.importToDependency,
                                    importToPomPaths = importToPomPaths,
                                    declaredDependencyKeysByPom = emptyMap(),
                                    remainingUnresolvedImports = unresolvedImportNames.toSet(),
                                ),
                                downloadsOk = false,
                            )
                            updateSummaryCard(
                                PROJECT_STATUS_TITLE,
                                listOf(
                                    summaryErrorRow(
                                        "${formatUnresolvedImportFileCounts(initialImportCount, affectedFileCount)} still remain",
                                        affectedFilesLinkText(initialImportCount, affectedFileCount),
                                    ) { showUnresolvedIssues() },
                                    summaryInfoRow("Cannot add dependencies because no pom.xml was found", "View report") { showAnalysisReport() },
                                ),
                            )
                            updateStatus("No pom.xml found in this project; cannot add dependencies.")
                            return
                        }

                        syncAnalysisStep(indicator, STEP_4)
                        val addedDependenciesByPom = addDependenciesToPoms(
                            project = project,
                            pomFiles = pomFiles,
                            importToDependency = resolvedArtifacts.importToDependency,
                            importToPomPaths = importToPomPaths,
                        )
                        val addedDependencies = addedDependenciesByPom.values
                            .flatten()
                            .distinctBy { "${it.groupId}:${it.artifactId}:${it.scope}" }
                        val addedCount = addedDependencies.size
                        val declaredDependencyKeysByPom = readDeclaredDependencyKeysByPomFiles()
                        val representativePomFile = pomFiles.firstOrNull()
                        if (representativePomFile == null) {
                            updateStatus("No pom.xml found in this project; cannot continue Maven reload.")
                            return
                        }
                        if (addedCount == 0) {
                            updateStatus(
                                formatStepMessage(
                                    4,
                                    "$STEP_4 No new dependencies needed; entries already exist in pom.xml.",
                                ),
                            )
                            latestAnalysisReport = AnalysisReport(
                                buildGroupedAnalysisRows(
                                    unresolvedImportNames = unresolvedImportNames,
                                    importToDependency = resolvedArtifacts.importToDependency,
                                    importToPomPaths = importToPomPaths,
                                    declaredDependencyKeysByPom = declaredDependencyKeysByPom,
                                    remainingUnresolvedImports = unresolvedImportNames.toSet(),
                                ),
                                downloadsOk = true,
                            )
                            updateSummaryCard(
                                PROJECT_STATUS_TITLE,
                                listOf(
                                    summaryInfoRow("Dependencies were already declared in pom.xml"),
                                    summaryInfoRow("No new dependencies were added", "View report") { showAnalysisReport() },
                                ),
                            )
                            syncAnalysisStep(
                                indicator,
                                "Step 5/6: dependencies already declared; continuing with Maven reload and resolution.",
                            )
                            syncAnalysisStep(indicator, STEP_6)
                            ApplicationManager.getApplication().invokeLater(
                                {
                                    if (project.isDisposed) return@invokeLater
                                    beginMavenReloadAndIndexing(
                                        project,
                                        representativePomFile,
                                        unresolvedImportNames,
                                        resolvedArtifacts.importToDependency,
                                        importToPomPaths,
                                        addedDependencies.sortedBy { "${it.groupId}:${it.artifactId}:${it.scope}" },
                                        downloadsOk = true,
                                        skipFullBuild = false,
                                    )
                                },
                                ModalityState.defaultModalityState(),
                            )
                        } else {
                            updateStatus(
                                formatStepMessage(
                                    4,
                                    "$STEP_4 Added $addedCount dependencies to pom.xml.",
                                ),
                            )
                            // Keep steps 5-6 on this background task so ProgressManager text/fraction stay in sync.
                            syncAnalysisStep(indicator, STEP_5)
                            ApplicationManager.getApplication().invokeAndWait(
                                Runnable {
                                    FileDocumentManager.getInstance().saveAllDocuments()
                                    pomFiles.forEach { it.refresh(false, false) }
                                },
                                ModalityState.defaultModalityState(),
                            )
                            syncAnalysisStep(
                                indicator,
                                "Step 5/6: Maven project reload will resolve repositories, credentials, and dependency downloads.",
                            )
                            syncAnalysisStep(indicator, STEP_6)
                            ApplicationManager.getApplication().invokeLater(
                                {
                                    if (project.isDisposed) return@invokeLater
                                    beginMavenReloadAndIndexing(
                                        project,
                                        representativePomFile,
                                        unresolvedImportNames,
                                        resolvedArtifacts.importToDependency,
                                        importToPomPaths,
                                        addedDependencies.sortedBy { "${it.groupId}:${it.artifactId}:${it.scope}" },
                                        downloadsOk = true,
                                        skipFullBuild = false,
                                    )
                                },
                                ModalityState.defaultModalityState(),
                            )
                        }
                    } catch (t: Throwable) {
                        Logger.getInstance(MyToolWindow::class.java)
                            .error("Dependency resolution background task failed", t)
                        val reason = t.message?.take(220) ?: t.javaClass.simpleName
                        updateSummaryCard(
                            PROJECT_STATUS_TITLE,
                            listOf(
                                summaryErrorRow("Dependency resolution failed during execution"),
                                summaryInfoRow("Details: $reason"),
                            ),
                        )
                        updateStatus(
                            "Dependency resolution failed: $reason. Check IDE log for stack trace and retry.",
                        )
                    } finally {
                        ApplicationManager.getApplication().invokeLater {
                            if (!project.isDisposed) analyzeButton.isEnabled = true
                        }
                    }
                }
            })
        }

        /**
         * Step 5 (Maven resolution via reload) then step 6 (IDE Maven reload + indexing)
         * so progress order matches user-facing steps.
         */
        private fun beginMavenReloadAndIndexing(
            project: Project,
            pomFile: VirtualFile,
            unresolvedImportNames: List<String>,
            importToDependency: Map<String, MavenDependency>,
            importToPomPaths: Map<String, Set<String>>,
            addedDependencies: List<MavenDependency>,
            downloadsOk: Boolean,
            skipFullBuild: Boolean = false,
        ) {
            FileDocumentManager.getInstance().saveAllDocuments()
            pomFile.refresh(false, false)
            val manager = MavenProjectsManager.getInstance(project)
            val classpathBaseline = currentClasspathModificationCount(project)
            requestMavenProjectRefresh(manager)
            updateStatus(
                formatStepMessage(
                    6,
                    "$STEP_6 Waiting for updated classpath...",
                ),
            )
            ApplicationManager.getApplication().executeOnPooledThread {
                if (project.isDisposed) return@executeOnPooledThread
                val reloadResult = awaitMavenReload(project, manager, classpathBaseline, waitedForSync = true)
                ApplicationManager.getApplication().invokeLater(
                    {
                        if (project.isDisposed) return@invokeLater
                        continueAfterMavenModelRefresh(
                            project,
                            unresolvedImportNames,
                            importToDependency,
                            importToPomPaths,
                            addedDependencies,
                            downloadsOk,
                            skipFullBuild,
                            reloadResult.classpathReady,
                            reloadResult.timedOut,
                        )
                    },
                    ModalityState.defaultModalityState(),
                )
            }
        }

        private fun requestMavenProjectRefresh(manager: MavenProjectsManager) {
            // Prefer newer incremental sync when available, but fall back to older Maven APIs for 2022.x.
            try {
                val syncSpecClass = Class.forName("org.jetbrains.idea.maven.buildtool.MavenSyncSpec")
                val incrementalSpec = syncSpecClass
                    .getMethod("incremental", String::class.java)
                    .invoke(null, "Demo plugin: refresh Maven model after pom.xml dependency changes")
                val incrementalUpdate = manager.javaClass.methods.firstOrNull { method ->
                    method.name == "scheduleUpdateAllMavenProjects" &&
                        method.parameterCount == 1 &&
                        method.parameterTypes[0] == syncSpecClass
                }
                if (incrementalUpdate != null) {
                    incrementalUpdate.invoke(manager, incrementalSpec)
                    return
                }
            } catch (_: Throwable) {
                // Fall through to older APIs below.
            }

            if (invokeNoArgMethodIfPresent(manager, "forceUpdateAllProjectsOrFindAllAvailablePomFiles")) return
            if (invokeNoArgMethodIfPresent(manager, "scheduleImportAndResolve")) return
            invokeNoArgMethodIfPresent(manager, "scheduleUpdateAllMavenProjects")
        }

        private fun invokeNoArgMethodIfPresent(target: Any, methodName: String): Boolean {
            val method = target.javaClass.methods.firstOrNull { it.name == methodName && it.parameterCount == 0 } ?: return false
            return try {
                method.invoke(target)
                true
            } catch (_: Throwable) {
                false
            }
        }

        private fun continueAfterMavenModelRefresh(
            project: Project,
            unresolvedImportNames: List<String>,
            importToDependency: Map<String, MavenDependency>,
            importToPomPaths: Map<String, Set<String>>,
            addedDependencies: List<MavenDependency>,
            downloadsOk: Boolean,
            skipFullBuild: Boolean,
            mavenClasspathReady: Boolean,
            mavenReloadTimedOut: Boolean,
        ) {
            if (!mavenClasspathReady) {
                val timeoutNote = if (mavenReloadTimedOut) "Timed out waiting for Maven reload." else "Maven model has not finished reloading."
                updateSummaryCard(
                    PROJECT_STATUS_TITLE,
                    listOf(
                        summaryInfoRow(timeoutNote),
                        summaryInfoRow("Proceeding with rebuild while Maven reload catches up", "View report") { showAnalysisReport() },
                    ),
                )
                updateStatusMultiline(
                    listOf(
                        "Step 6/6: Maven reload is still in progress; starting a programmatic rebuild now.",
                        "If imports remain unresolved after build, Maven reload may still be running.",
                        "Re-run Analyzer once Maven import completes.",
                    ),
                )
                waitForIndexingAndBuild(
                    project,
                    unresolvedImportNames,
                    importToDependency,
                            importToPomPaths,
                    addedDependencies,
                    false,
                )
                return
            }
            val delayMs = if (skipFullBuild) FAST_PATH_MODEL_REFRESH_DELAY_MS else FULL_PATH_MODEL_REFRESH_DELAY_MS
            val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, project)
            val startWait = Runnable {
                if (project.isDisposed) return@Runnable
                DumbService.getInstance(project).runWhenSmart {
                    if (skipFullBuild) {
                        updateStatus(formatStepMessage(6, "$STEP_6 Refreshing Maven project model..."))
                        ApplicationManager.getApplication().executeOnPooledThread {
                            if (project.isDisposed) return@executeOnPooledThread
                            verifyImportsResolved(
                                project,
                                unresolvedImportNames,
                                importToDependency,
                                importToPomPaths,
                                addedDependencies,
                                downloadsOk,
                            )
                        }
                    } else {
                        waitForIndexingAndBuild(
                            project,
                            unresolvedImportNames,
                            importToDependency,
                            importToPomPaths,
                            addedDependencies,
                            downloadsOk,
                        )
                    }
                }
            }
            alarm.addRequest(startWait, delayMs)
        }

        private fun awaitMavenReload(
            project: Project,
            manager: MavenProjectsManager,
            baselineClasspathStamp: Long,
            waitedForSync: Boolean,
        ): MavenReloadResult {
            if (!waitedForSync) {
                return MavenReloadResult(classpathReady = true, timedOut = false)
            }

            val startedAt = System.currentTimeMillis()
            var sawBusyState = false
            while (!project.isDisposed) {
                val busy = isMavenRefreshInProgress(manager)
                if (busy) sawBusyState = true
                val classpathUpdated = currentClasspathModificationCount(project) > baselineClasspathStamp
                if (classpathUpdated && (!busy || sawBusyState)) {
                    return MavenReloadResult(classpathReady = true, timedOut = false)
                }
                if (System.currentTimeMillis() - startedAt >= MAVEN_RELOAD_WAIT_TIMEOUT_MS) {
                    return MavenReloadResult(classpathReady = false, timedOut = true)
                }
                try {
                    Thread.sleep(MAVEN_RELOAD_POLL_INTERVAL_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return MavenReloadResult(classpathReady = false, timedOut = false)
                }
            }
            return MavenReloadResult(classpathReady = false, timedOut = false)
        }

        private fun currentClasspathModificationCount(project: Project): Long =
            ProjectRootManager.getInstance(project).modificationCount

        private fun isMavenRefreshInProgress(manager: MavenProjectsManager): Boolean {
            val methodCandidates = listOf(
                "isImporting",
                "isResolving",
                "hasScheduledImports",
                "hasScheduledImport",
                "hasScheduledResolve",
                "hasScheduledResolving",
            )
            for (name in methodCandidates) {
                val value = invokeNoArgBooleanMethodIfPresent(manager, name) ?: continue
                if (value) return true
            }
            // If Maven manager introspection is unavailable for this IDE version,
            // rely on classpath stamp changes and timeout fallback.
            return false
        }

        private fun invokeNoArgBooleanMethodIfPresent(target: Any, methodName: String): Boolean? {
            val method = target.javaClass.methods.firstOrNull { it.name == methodName && it.parameterCount == 0 } ?: return null
            return try {
                (method.invoke(target) as? Boolean)
            } catch (_: Throwable) {
                null
            }
        }

        private fun findUnresolvedImports(
            project: Project,
            indicator: ProgressIndicator,
            reportSteps: Boolean = true
        ): List<UnresolvedImport> {
            return findUnresolvedImportLocations(project, indicator, reportSteps)
                .groupBy { it.fqName }
                .map { (fqName, locations) ->
                    UnresolvedImport(fqName, locations.all { it.onlyFromTestSources })
                }
        }

        private fun findUnresolvedImportLocations(
            project: Project,
            indicator: ProgressIndicator,
            reportSteps: Boolean = true
        ): List<UnresolvedImportLocation> {
            if (reportSteps) {
                syncAnalysisStep(indicator, STEP_1)
            }
            val javaFiles = ReadAction.compute<List<VirtualFile>, RuntimeException> {
                val scope = GlobalSearchScope.projectScope(project)
                FilenameIndex.getAllFilesByExt(project, "java", scope).toList()
            }
            if (reportSteps) {
                syncAnalysisStep(indicator, STEP_2)
            }
            val unresolvedLocations = mutableListOf<UnresolvedImportLocation>()
            val importResolutionCache = mutableMapOf<String, Boolean>()
            ReadAction.run<RuntimeException> {
                val fileIndex = ProjectFileIndex.getInstance(project)
                var processed = 0
                for (file in javaFiles) {
                    if (indicator.isCanceled) return@run
                    processed += 1
                    if (processed == 1 || processed % IMPORT_SCAN_PROGRESS_INTERVAL == 0 || processed == javaFiles.size) {
                        indicator.text2 = if (reportSteps) file.name else file.name
                        indicator.fraction = processed.toDouble() / javaFiles.size.coerceAtLeast(1)
                    }

                    val psiFile = PsiManager.getInstance(project).findFile(file) as? PsiJavaFile ?: continue
                    val inTest = try {
                        fileIndex.isInTestSourceContent(file)
                    } catch (_: Throwable) {
                        false
                    }
                    val moduleName = try {
                        fileIndex.getModuleForFile(file)?.name.orEmpty()
                    } catch (_: Throwable) {
                        ""
                    }
                    val module = try {
                        fileIndex.getModuleForFile(file)
                    } catch (_: Throwable) {
                        null
                    }
                    val resolutionContext = "${if (inTest) "test" else "main"}|$moduleName"
                    val imports = psiFile.importList?.allImportStatements.orEmpty()
                    for (importStatement in imports) {
                        val qualifiedName = normalizeImportForResolution(importStatement) ?: continue
                        val cacheKey = importResolutionCacheKey(importStatement, qualifiedName, resolutionContext)
                        val unresolved = importResolutionCache.getOrPut(cacheKey) {
                            !isImportResolvable(project, importStatement, qualifiedName, module, inTest)
                        }
                        if (unresolved) {
                            val displayPath = project.basePath?.let { basePath ->
                                file.path.removePrefix(basePath).removePrefix("/")
                                    .removePrefix("\\")
                                    .ifBlank { file.path }
                            } ?: file.path
                            unresolvedLocations += UnresolvedImportLocation(
                                fqName = qualifiedName,
                                onlyFromTestSources = inTest,
                                ownerFile = file,
                                ownerDisplayPath = displayPath,
                                ownerModuleName = moduleName.ifBlank { null },
                                ownerPomPath = findNearestPomPath(file.path, project.basePath),
                            )
                        }
                    }
                }
            }
            return unresolvedLocations
        }

        private fun isImportResolvable(
            project: Project,
            importStatement: com.intellij.psi.PsiImportStatementBase,
            qualifiedName: String,
            module: Module?,
            inTestSources: Boolean,
        ): Boolean {
            // Fast path from PSI import resolve.
            if (importStatement.resolve() != null) return true

            val scope = module?.let {
                GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(it, inTestSources)
            } ?: importStatement.resolveScope

            if (importStatement is PsiImportStaticStatement && !importStatement.isOnDemand) {
                val staticMemberName = importStatement.referenceName?.trim().orEmpty()
                if (staticMemberName.isBlank()) return false
                val ownerClass = JavaPsiFacade.getInstance(project).findClass(qualifiedName, scope)
                    ?: return false
                if (ownerClass.findFieldByName(staticMemberName, true) != null) return true
                if (ownerClass.findMethodsByName(staticMemberName, true).isNotEmpty()) return true
                if (ownerClass.findInnerClassByName(staticMemberName, true) != null) return true
                return false
            }

            // Fallback for newer IDE lifecycles where import resolve can be temporarily stale.
            val facade = JavaPsiFacade.getInstance(project)
            if (qualifiedName.endsWith(".*")) {
                val packageName = qualifiedName.removeSuffix(".*")
                return facade.findPackage(packageName)?.getDirectories(scope)?.isNotEmpty() == true
            }
            return facade.findClass(qualifiedName, scope) != null
        }

        private fun normalizeImportForResolution(importStatement: com.intellij.psi.PsiImportStatementBase): String? {
            val qualifiedName = importStatement.importReference?.qualifiedName?.trim().orEmpty()
            if (qualifiedName.isBlank()) return null
            return when {
                importStatement is PsiImportStaticStatement && !importStatement.isOnDemand ->
                    qualifiedName.substringBeforeLast('.', missingDelimiterValue = "").takeIf { it.isNotBlank() }
                !importStatement.isOnDemand -> qualifiedName
                importStatement is PsiImportStaticStatement -> qualifiedName
                else -> "$qualifiedName.*"
            }
        }

        private fun importResolutionCacheKey(
            importStatement: com.intellij.psi.PsiImportStatementBase,
            normalizedQualifiedName: String,
            resolutionContext: String,
        ): String {
            if (importStatement is PsiImportStaticStatement && !importStatement.isOnDemand) {
                val referenceQualifiedName = importStatement.importReference?.qualifiedName?.trim().orEmpty()
                if (referenceQualifiedName.isNotBlank()) return "$resolutionContext|static:$referenceQualifiedName"
            }
            return "$resolutionContext|$normalizedQualifiedName"
        }

        private fun buildUnresolvedClassIssues(locations: List<UnresolvedImportLocation>): List<UnresolvedClassIssue> =
            locations
                .groupBy { it.ownerFile }
                .map { (_, fileLocations) ->
                    val first = fileLocations.first()
                    UnresolvedClassIssue(
                        ownerFile = first.ownerFile,
                        ownerDisplayPath = first.ownerDisplayPath,
                        unresolvedImports = fileLocations.map { it.fqName }.distinct().sorted(),
                    )
                }
                .sortedBy { it.ownerDisplayPath.lowercase() }

        private fun findMissingImportFqNames(project: Project, indicator: ProgressIndicator): Set<String> =
            findUnresolvedImports(project, indicator, reportSteps = false).map { it.fqName }.toSet()

        private fun resolveArtifacts(
            imports: List<UnresolvedImport>,
            indicator: ProgressIndicator
        ): ResolvedArtifactsResult {
            val settings = ReadAction.compute<DemoPluginSettingsState, RuntimeException> {
                DemoPluginProjectSettings.getInstance(project).state
            }
            val mavenSettingsFiles = if (settings.useLocalSettingsXml) resolveMavenSettingsFiles(project) else null
            val metadataBases = if (settings.useLocalSettingsXml) {
                buildRepositoryBasesFromSettingsXml(mavenSettingsFiles)
            } else {
                defaultMetadataBases(settings)
            }
            val searchEndpoints = if (settings.useLocalSettingsXml) {
                buildSearchEndpointsFromRepositoryBases(metadataBases)
            } else {
                buildConfiguredSearchEndpoints(settings)
            }
            val hasRemoteRepository = searchEndpoints.isNotEmpty()
            if (!hasRemoteRepository) {
                if (settings.useLocalSettingsXml) {
                    updateStatus("No compatible search API endpoint detected from IntelliJ Maven settings.xml; using local repository only.")
                } else {
                    updateStatus("Remote repositories disabled; searching local Maven repository only.")
                }
            } else if (settings.useLocalSettingsXml) {
                updateStatus("Using search endpoints detected from IntelliJ Maven settings.xml for dependency search and downloads.")
            }
            val distinct = imports.distinctBy { it.fqName }
            val localIndex = LocalMavenRepositoryIndex.getOrCreate(project)
            localIndex.warmForClassNames(distinct.map { it.fqName }.filterNot { it.endsWith(".*") })
            val localRepo = LocalMavenRepositoryResolver.resolveRepositoryRoot(project)
            val latestVersionCache = ConcurrentHashMap<String, String>()
            val latestVersionMisses = ConcurrentHashMap.newKeySet<String>()

            val aggregated = linkedMapOf<String, Pair<MavenDependency, Boolean>>()
            val dependencyKeyByImport = linkedMapOf<String, String>()
            var allFromLocal = true
            val resolutions = resolveArtifactsInParallel(
                distinct,
                localIndex,
                localRepo,
                searchEndpoints,
                metadataBases,
                indicator,
                latestVersionCache,
                latestVersionMisses,
            )
            for (resolution in resolutions) {
                val imp = resolution.unresolvedImport
                val dep = resolution.dependency
                val fromLocal = resolution.fromLocalRepository
                if (dep == null) continue
                if (!fromLocal) allFromLocal = false
                val key = "${dep.groupId}:${dep.artifactId}"
                dependencyKeyByImport[imp.fqName] = key
                aggregated.merge(key, Pair(dep, imp.onlyFromTestSources)) { old, new ->
                    Pair(old.first, old.second && new.second)
                }
            }
            val dependenciesByKey = aggregated.mapValues { (_, pair) ->
                val (dep, onlyTest) = pair
                val scope = if (settings.includeTestScopeDependencies && onlyTest) "test" else "compile"
                dep.copy(scope = scope)
            }
            val importToDependency = dependencyKeyByImport.mapNotNull { (fqName, key) ->
                dependenciesByKey[key]?.let { fqName to it }
            }.toMap()
            return ResolvedArtifactsResult(
                dependencies = dependenciesByKey.values.toSet(),
                importToDependency = importToDependency,
                allFromLocalRepository = allFromLocal && dependenciesByKey.isNotEmpty(),
            )
        }

        private fun resolveArtifactsInParallel(
            imports: List<UnresolvedImport>,
            localIndex: LocalMavenRepositoryIndex,
            localRepo: File,
            searchEndpoints: List<SearchEndpoint>,
            metadataBases: List<String>,
            indicator: ProgressIndicator,
            latestVersionCache: ConcurrentHashMap<String, String>,
            latestVersionMisses: MutableSet<String>,
        ): List<SearchResolution> {
            if (imports.isEmpty()) return emptyList()

            val parallelism = minOf(
                imports.size,
                DEPENDENCY_SEARCH_MAX_PARALLELISM,
                maxOf(1, Runtime.getRuntime().availableProcessors() / 2),
            )
            if (parallelism <= 1) {
                var processed = 0
                return imports.map { unresolvedImport ->
                    if (indicator.isCanceled) {
                        return@map SearchResolution(unresolvedImport, null, fromLocalRepository = false)
                    }
                    val (dependency, fromLocal) = searchRepositories(
                        unresolvedImport.fqName,
                        localIndex,
                        localRepo,
                        searchEndpoints,
                        metadataBases,
                        latestVersionCache,
                        latestVersionMisses,
                    )
                    processed += 1
                    indicator.text2 = unresolvedImport.fqName
                    indicator.fraction = processed.toDouble() / imports.size.coerceAtLeast(1)
                    if (
                        processed == 1 ||
                        processed % SEARCH_PROGRESS_STATUS_INTERVAL == 0 ||
                        processed == imports.size
                    ) {
                        updateStatus(
                            formatStepMessage(
                                3,
                                "$STEP_3 ($processed/${imports.size})",
                            ),
                        )
                    }
                    SearchResolution(unresolvedImport, dependency, fromLocal)
                }
            }

            val executor = Executors.newFixedThreadPool(parallelism) { runnable ->
                Thread(runnable, "demo-maven-search").apply { isDaemon = true }
            }
            return try {
                val completion = ExecutorCompletionService<SearchResolution>(executor)
                imports.forEach { unresolvedImport ->
                    completion.submit {
                        if (indicator.isCanceled) {
                            return@submit SearchResolution(unresolvedImport, null, fromLocalRepository = false)
                        }
                        val (dependency, fromLocal) = searchRepositories(
                            unresolvedImport.fqName,
                            localIndex,
                            localRepo,
                            searchEndpoints,
                            metadataBases,
                            latestVersionCache,
                            latestVersionMisses,
                        )
                        SearchResolution(unresolvedImport, dependency, fromLocal)
                    }
                }

                val results = ArrayList<SearchResolution>(imports.size)
                var processed = 0
                repeat(imports.size) {
                    if (indicator.isCanceled) return@repeat
                    val result = try {
                        completion.take().get()
                    } catch (_: Exception) {
                        null
                    }
                    processed += 1
                    val currentImportName = result?.unresolvedImport?.fqName ?: "Searching Maven repositories..."
                    indicator.text2 = currentImportName
                    indicator.fraction = processed.toDouble() / imports.size.coerceAtLeast(1)
                    if (
                        processed == 1 ||
                        processed % SEARCH_PROGRESS_STATUS_INTERVAL == 0 ||
                        processed == imports.size
                    ) {
                        updateStatus(
                            formatStepMessage(
                                3,
                                "$STEP_3 ($processed/${imports.size})",
                            ),
                        )
                    }
                    if (result != null) {
                        results += result
                    }
                }
                results
            } finally {
                executor.shutdownNow()
            }
        }

        private fun buildConfiguredSearchEndpoints(settings: DemoPluginSettingsState): List<SearchEndpoint> {
            val endpoints = mutableListOf<SearchEndpoint>()
            if (settings.mavenCentralEnabled) {
                endpoints += SearchEndpoint(
                    url = MAVEN_CENTRAL_SOLR_BASE.trimEnd('/'),
                    apiType = SearchApiType.SOLR,
                    source = "Maven Central",
                )
            }
            if (settings.customRepositoryUrlEnabled) {
                val raw = settings.customRepositoryUrl.trim()
                if (raw.isNotEmpty()) {
                    detectSearchEndpoint(raw)?.let { endpoints += it.copy(source = "Custom Repo URL") }
                }
            }
            if (settings.customSearchApiEndpointEnabled) {
                val raw = settings.customSearchApiEndpoint.trim()
                if (raw.isNotEmpty()) {
                    detectSearchEndpoint(raw)?.let { endpoints += it.copy(source = "Custom Search API") }
                }
            }
            return endpoints.distinctBy { "${it.apiType}:${it.url}" }
        }

        private fun defaultMetadataBases(settings: DemoPluginSettingsState): List<String> {
            val bases = mutableListOf<String>()
            if (settings.mavenCentralEnabled) {
                bases += "https://repo1.maven.org/maven2"
            }
            if (settings.customRepositoryUrlEnabled) {
                val raw = settings.customRepositoryUrl.trim()
                if (raw.isNotEmpty()) {
                    bases += MavenSettingsXmlSupport.normalizeRepositoryBase(raw)
                }
            }
            return bases.distinct()
        }

        private fun buildSearchEndpointsFromRepositoryBases(repositoryBases: List<String>): List<SearchEndpoint> {
            val endpoints = mutableListOf<SearchEndpoint>()
            for (repositoryBase in repositoryBases) {
                detectSearchEndpoint(repositoryBase)?.let { endpoints += it }
            }
            val settings = ReadAction.compute<DemoPluginSettingsState, RuntimeException> {
                DemoPluginProjectSettings.getInstance(project).state
            }
            if (settings.customSearchApiEndpointEnabled) {
                val raw = settings.customSearchApiEndpoint.trim()
                if (raw.isNotEmpty()) {
                    detectSearchEndpoint(raw)?.let { endpoints += it.copy(source = "Custom Search API") }
                }
            }
            endpoints += SearchEndpoint(
                url = MAVEN_CENTRAL_SOLR_BASE.trimEnd('/'),
                apiType = SearchApiType.SOLR,
                source = "Maven Central",
            )
            return endpoints.distinctBy { "${it.apiType}:${it.url}" }
        }

        private fun detectSearchEndpoint(rawBase: String): SearchEndpoint? {
            val normalized = rawBase.trim().trimEnd('/')
            if (normalized.isEmpty()) return null
            val lower = normalized.lowercase()
            return when {
                lower.contains("repo1.maven.org/maven2") || lower.contains("repo.maven.apache.org/maven2") ||
                    lower.contains("search.maven.org/solrsearch") -> SearchEndpoint(
                        url = MAVEN_CENTRAL_SOLR_BASE.trimEnd('/'),
                        apiType = SearchApiType.SOLR,
                        source = "Maven Central",
                    )

                lower.contains("/service/rest/") || lower.contains("/repository/") || lower.contains("nexus") ->
                    SearchEndpoint(
                        url = normalizeNexusSearchAssetsEndpoint(normalized),
                        apiType = SearchApiType.NEXUS,
                        source = "Nexus",
                    )

                lower.contains("/artifactory/") || lower.contains("jfrog") || lower.contains("artifactory") ->
                    SearchEndpoint(
                        url = normalizeArtifactoryGavcEndpoint(normalized),
                        apiType = SearchApiType.ARTIFACTORY,
                        source = "Artifactory",
                    )

                lower.contains("solrsearch/select") || lower.endsWith("/search") || lower.endsWith("/solrsearch") ->
                    SearchEndpoint(
                        url = normalizeSolrSelectBase(normalized),
                        apiType = SearchApiType.SOLR,
                        source = "Solr",
                    )

                else -> null
            }
        }

        private fun normalizeNexusSearchAssetsEndpoint(raw: String): String {
            val value = raw.trim().trimEnd('/')
            val lower = value.lowercase()
            val serviceRestMarker = "/service/rest/"
            val serviceRestIdx = lower.indexOf(serviceRestMarker)
            if (serviceRestIdx >= 0) {
                val root = value.substring(0, serviceRestIdx + serviceRestMarker.length).trimEnd('/')
                return "$root/v1/search/assets"
            }
            val repositoryMarker = "/repository/"
            val repositoryIdx = lower.indexOf(repositoryMarker)
            if (repositoryIdx >= 0) {
                val root = value.substring(0, repositoryIdx).trimEnd('/')
                return "$root/service/rest/v1/search/assets"
            }
            return "$value/service/rest/v1/search/assets"
        }

        private fun normalizeArtifactoryGavcEndpoint(raw: String): String {
            val value = raw.trim().trimEnd('/')
            val lower = value.lowercase()
            val apiMarker = "/api/search"
            val apiIdx = lower.indexOf(apiMarker)
            if (apiIdx >= 0) {
                val root = value.substring(0, apiIdx).trimEnd('/')
                return "$root/api/search/gavc"
            }
            val marker = "/artifactory"
            val idx = lower.indexOf(marker)
            if (idx >= 0) {
                val root = value.substring(0, idx + marker.length).trimEnd('/')
                return "$root/api/search/gavc"
            }
            return "$value/api/search/gavc"
        }

        private fun resolveMavenSettingsFiles(project: Project): MavenSettingsFiles {
            val generalSettings = MavenProjectsManager.getInstance(project).generalSettings

            fun readSettingsPath(vararg names: String): File? {
                for (name in names) {
                    val path = runCatching {
                        val method = generalSettings.javaClass.methods.firstOrNull {
                            it.name == name && it.parameterCount == 0
                        } ?: return@runCatching null
                        method.invoke(generalSettings) as? String
                    }.getOrNull()?.trim().orEmpty()
                    if (path.isNotBlank()) {
                        val file = File(path)
                        if (file.isFile) return file
                    }
                }
                return null
            }

            val userSettings = readSettingsPath("getUserSettingsFile", "getUserSettingsFilePath")
                ?: File(System.getProperty("user.home"), ".m2${File.separator}settings.xml").takeIf { it.isFile }
            val globalSettings = readSettingsPath("getGlobalSettingsFile", "getGlobalSettingsFilePath")
                ?: resolveGlobalSettingsFallback()
            return MavenSettingsFiles(userSettings = userSettings, globalSettings = globalSettings)
        }

        private fun resolveGlobalSettingsFallback(): File? {
            val mavenHome = runCatching {
                MavenProjectsManager.getInstance(project).generalSettings.mavenHome?.trim().orEmpty()
            }.getOrNull().orEmpty()
            if (mavenHome.isBlank() || mavenHome.equals("Bundled", ignoreCase = true) || mavenHome.contains("wrapper", ignoreCase = true)) {
                return null
            }
            return File(mavenHome, "conf${File.separator}settings.xml").takeIf { it.isFile }
        }

        private fun buildRepositoryBasesFromSettingsXml(files: MavenSettingsFiles?): List<String> {
            val merged = linkedMapOf<String, String>()
            if (files == null) {
                merged.putIfAbsent(MAVEN_CENTRAL_METADATA_BASE, MAVEN_CENTRAL_METADATA_BASE)
                return merged.values.toList()
            }
            files.globalSettings?.let {
                MavenSettingsXmlSupport.readRepositoriesFromSettingsFile(it).forEach { repo ->
                    merged.putIfAbsent(repo, repo)
                }
            }
            files.userSettings?.let {
                MavenSettingsXmlSupport.readRepositoriesFromSettingsFile(it).forEach { repo ->
                    merged.putIfAbsent(repo, repo)
                }
            }
            merged.putIfAbsent(MAVEN_CENTRAL_METADATA_BASE, MAVEN_CENTRAL_METADATA_BASE)
            return merged.values.toList()
        }

        private fun searchRepositories(
            fullyQualifiedClass: String,
            localIndex: LocalMavenRepositoryIndex,
            localRepo: File,
            searchEndpoints: List<SearchEndpoint>,
            metadataBases: List<String>,
            latestVersionCache: ConcurrentHashMap<String, String>,
            latestVersionMisses: MutableSet<String>,
        ): Pair<MavenDependency?, Boolean> {
            if (!fullyQualifiedClass.endsWith(".*")) {
                localIndex.findClass(fullyQualifiedClass)?.let { local ->
                    return local to true
                }
            }

            fallbackDependencyForImport(
                fullyQualifiedClass = fullyQualifiedClass,
                localRepo = localRepo,
                metadataBases = metadataBases,
                latestVersionCache = latestVersionCache,
                latestVersionMisses = latestVersionMisses,
            )?.let { return it to false }

            if (searchEndpoints.isEmpty()) return null to false

            for (endpoint in searchEndpoints) {
                searchAtEndpoint(
                    fullyQualifiedClass,
                    endpoint,
                    localRepo,
                    metadataBases,
                    latestVersionCache,
                    latestVersionMisses,
                )
                    ?.let { return it to false }
            }
            return null to false
        }

        private fun normalizeSolrSelectBase(raw: String): String {
            var b = raw.trim().trimEnd('/')
            if (!b.endsWith("select", ignoreCase = true)) {
                b = if (b.endsWith("solrsearch", ignoreCase = true)) "$b/select" else "$b/solrsearch/select"
            }
            return b
        }

        private fun searchAtEndpoint(
            fullyQualifiedClass: String,
            endpoint: SearchEndpoint,
            localRepo: File,
            metadataBases: List<String>,
            latestVersionCache: ConcurrentHashMap<String, String>,
            latestVersionMisses: MutableSet<String>,
        ): MavenDependency? {
            return when (endpoint.apiType) {
                SearchApiType.SOLR -> searchAtSolrBase(
                    fullyQualifiedClass = fullyQualifiedClass,
                    solrSelectBase = endpoint.url,
                    localRepo = localRepo,
                    metadataBases = metadataBases,
                    latestVersionCache = latestVersionCache,
                    latestVersionMisses = latestVersionMisses,
                )

                SearchApiType.ARTIFACTORY -> searchAtGavSearchEndpoint(
                    fullyQualifiedClass = fullyQualifiedClass,
                    endpoint = endpoint,
                    localRepo = localRepo,
                    metadataBases = metadataBases,
                    latestVersionCache = latestVersionCache,
                    latestVersionMisses = latestVersionMisses,
                )

                SearchApiType.NEXUS -> searchAtGavSearchEndpoint(
                    fullyQualifiedClass = fullyQualifiedClass,
                    endpoint = endpoint,
                    localRepo = localRepo,
                    metadataBases = metadataBases,
                    latestVersionCache = latestVersionCache,
                    latestVersionMisses = latestVersionMisses,
                )
            }
        }

        private fun searchAtSolrBase(
            fullyQualifiedClass: String,
            solrSelectBase: String,
            localRepo: File,
            metadataBases: List<String>,
            latestVersionCache: ConcurrentHashMap<String, String>,
            latestVersionMisses: MutableSet<String>,
        ): MavenDependency? {
            if (fullyQualifiedClass.endsWith(".*")) {
                val packageName = fullyQualifiedClass.removeSuffix(".*")
                val packageCandidates = searchByPackageHeuristics(packageName, solrSelectBase, fullyQualifiedClass)
                if (packageCandidates.isNullOrEmpty()) {
                    updateStatus("No repository artifact candidates found for wildcard import package $packageName.")
                    return null
                }
                val selectedForPackage = selectBestDependency(fullyQualifiedClass, packageCandidates) ?: return null
                val packageVersion = fetchLatestVersion(
                    selectedForPackage,
                    localRepo,
                    metadataBases,
                    latestVersionCache,
                    latestVersionMisses,
                )
                return if (packageVersion != null) {
                    selectedForPackage.copy(version = packageVersion)
                } else {
                    selectedForPackage
                }
            }

            val className = fullyQualifiedClass.substringAfterLast('.')
            val fcCandidates = executeMavenCentralRequest(
                solrSelectBase,
                "fc:\"$fullyQualifiedClass\"",
                fullyQualifiedClass,
                rows = 20,
            ).orEmpty()
            val hintedCandidates = executeWithGroupHints(fullyQualifiedClass, solrSelectBase).orEmpty()
            val classCandidates = executeMavenCentralRequest(
                solrSelectBase,
                "c:\"$className\"",
                fullyQualifiedClass,
                rows = 50,
            ).orEmpty()
            val candidates = (fcCandidates + hintedCandidates + classCandidates)
                .distinctBy { "${it.groupId}:${it.artifactId}" }
            if (candidates.isEmpty()) return null
            val selected = selectBestDependency(fullyQualifiedClass, candidates) ?: return null
            val latestVersion = fetchLatestVersion(
                selected,
                localRepo,
                metadataBases,
                latestVersionCache,
                latestVersionMisses,
            )
            return if (latestVersion != null) {
                selected.copy(version = latestVersion)
            } else {
                selected
            }
        }

        private fun searchAtGavSearchEndpoint(
            fullyQualifiedClass: String,
            endpoint: SearchEndpoint,
            localRepo: File,
            metadataBases: List<String>,
            latestVersionCache: ConcurrentHashMap<String, String>,
            latestVersionMisses: MutableSet<String>,
        ): MavenDependency? {
            val packageName = if (fullyQualifiedClass.endsWith(".*")) {
                fullyQualifiedClass.removeSuffix(".*")
            } else {
                fullyQualifiedClass.substringBeforeLast('.', missingDelimiterValue = "")
            }
            if (packageName.isBlank()) return null

            val candidates = searchByCoordinatesHeuristics(packageName, fullyQualifiedClass, endpoint) ?: return null
            val selected = selectBestDependency(fullyQualifiedClass, candidates) ?: return null
            val latestVersion = fetchLatestVersion(
                selected,
                localRepo,
                metadataBases,
                latestVersionCache,
                latestVersionMisses,
            )
            return latestVersion?.let { selected.copy(version = it) } ?: selected
        }

        private fun executeWithGroupHints(
            fullyQualifiedClass: String,
            solrSelectBase: String
        ): List<MavenDependency>? {
            val packageName = fullyQualifiedClass.substringBeforeLast('.', missingDelimiterValue = "")
            if (packageName.isBlank()) return null
            val className = fullyQualifiedClass.substringAfterLast('.')
            val parts = packageName.split('.')
            if (parts.size < 2) return null

            val groupHints = mutableListOf<String>()
            for (i in parts.size downTo 2) {
                groupHints.add(parts.take(i).joinToString("."))
            }
            for (hint in groupHints) {
                val result = executeMavenCentralRequest(
                    solrSelectBase,
                    "c:\"$className\" AND g:\"$hint\"",
                    hint,
                    rows = 30,
                )
                if (!result.isNullOrEmpty()) return result
            }
            return null
        }

        private fun searchByPackageHeuristics(
            packageName: String,
            solrSelectBase: String,
            importName: String,
        ): List<MavenDependency>? {
            val segments = packageName.split('.').filter { it.isNotBlank() }
            if (segments.size < 2) return null

            val groupHints = buildGroupHints(segments)
            val artifactHints = buildArtifactHints(segments)

            for (groupHint in groupHints) {
                for (artifactHint in artifactHints) {
                    val query = "g:\"$groupHint\" AND a:\"$artifactHint\""
                    val result = executeMavenCentralRequest(solrSelectBase, query, importName, rows = 30)
                    if (!result.isNullOrEmpty()) return result
                }
            }

            for (artifactHint in artifactHints) {
                val result = executeMavenCentralRequest(
                    solrSelectBase,
                    "a:\"$artifactHint\"",
                    importName,
                    rows = 30,
                )
                if (!result.isNullOrEmpty()) return result
            }
            return null
        }

        private fun searchByCoordinatesHeuristics(
            packageName: String,
            importName: String,
            endpoint: SearchEndpoint,
        ): List<MavenDependency>? {
            val segments = packageName.split('.').filter { it.isNotBlank() }
            if (segments.size < 2) return null
            val groupHints = buildGroupHints(segments)
            val artifactHints = buildArtifactHints(segments)
            for (groupHint in groupHints) {
                for (artifactHint in artifactHints) {
                    val result = executeCoordinateSearchRequest(endpoint, groupHint, artifactHint, importName)
                    if (!result.isNullOrEmpty()) return result
                }
            }
            for (artifactHint in artifactHints) {
                val result = executeCoordinateSearchRequest(endpoint, null, artifactHint, importName)
                if (!result.isNullOrEmpty()) return result
            }
            return null
        }

        private fun executeCoordinateSearchRequest(
            endpoint: SearchEndpoint,
            groupHint: String?,
            artifactHint: String,
            importName: String,
        ): List<MavenDependency>? {
            return when (endpoint.apiType) {
                SearchApiType.SOLR -> {
                    val query = if (groupHint.isNullOrBlank()) {
                        "a:\"$artifactHint\""
                    } else {
                        "g:\"$groupHint\" AND a:\"$artifactHint\""
                    }
                    executeMavenCentralRequest(endpoint.url, query, importName, rows = 30)
                }

                SearchApiType.ARTIFACTORY -> executeArtifactoryGavcRequest(
                    endpoint = endpoint,
                    groupHint = groupHint,
                    artifactHint = artifactHint,
                    importName = importName,
                )

                SearchApiType.NEXUS -> executeNexusSearchAssetsRequest(
                    endpoint = endpoint,
                    groupHint = groupHint,
                    artifactHint = artifactHint,
                    importName = importName,
                )
            }
        }

        private fun executeArtifactoryGavcRequest(
            endpoint: SearchEndpoint,
            groupHint: String?,
            artifactHint: String,
            importName: String,
        ): List<MavenDependency>? {
            val params = mutableListOf(
                "a=${URLEncoder.encode(artifactHint, StandardCharsets.UTF_8.toString())}",
            )
            if (!groupHint.isNullOrBlank()) {
                params += "g=${URLEncoder.encode(groupHint, StandardCharsets.UTF_8.toString())}"
            }
            val url = URL("${endpoint.url}?${params.joinToString("&")}")
            return executeSearchRequest(url, importName, endpoint, ::parseArtifactoryGavcResponse)
        }

        private fun parseArtifactoryGavcResponse(response: String): List<MavenDependency>? {
            return try {
                val root = JsonParser.parseString(response).asJsonObject
                val results = root.getAsJsonArray("results") ?: return null
                val parsed = results.mapNotNull { resultElement ->
                    val uri = resultElement.asJsonObject.get("uri")?.asString?.trim().orEmpty()
                    if (uri.isBlank()) return@mapNotNull null
                    parseDependencyFromArtifactoryUri(uri)
                }.distinctBy { "${it.groupId}:${it.artifactId}" }
                parsed.takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
        }

        private fun parseDependencyFromArtifactoryUri(uri: String): MavenDependency? {
            val path = uri.substringAfter("/storage/", missingDelimiterValue = "")
            if (path.isBlank()) return null
            val segments = path.split('/').filter { it.isNotBlank() }
            if (segments.size < 4) return null
            val artifactId = segments[segments.size - 2]
            val version = segments[segments.size - 1]
            val groupSegments = segments.subList(1, segments.size - 2)
            if (artifactId.isBlank() || groupSegments.isEmpty()) return null
            return MavenDependency(
                groupId = groupSegments.joinToString("."),
                artifactId = artifactId,
                version = version,
            )
        }

        private fun executeNexusSearchAssetsRequest(
            endpoint: SearchEndpoint,
            groupHint: String?,
            artifactHint: String,
            importName: String,
        ): List<MavenDependency>? {
            val params = mutableListOf(
                "maven.artifactId=${URLEncoder.encode(artifactHint, StandardCharsets.UTF_8.toString())}",
                "sort=version",
                "direction=desc",
            )
            if (!groupHint.isNullOrBlank()) {
                params += "maven.groupId=${URLEncoder.encode(groupHint, StandardCharsets.UTF_8.toString())}"
            }
            val url = URL("${endpoint.url}?${params.joinToString("&")}")
            return executeSearchRequest(url, importName, endpoint, ::parseNexusAssetsResponse)
        }

        private fun parseNexusAssetsResponse(response: String): List<MavenDependency>? {
            return try {
                val root = JsonParser.parseString(response).asJsonObject
                val items = root.getAsJsonArray("items") ?: return null
                val parsed = items.mapNotNull { element ->
                    val item = element.asJsonObject
                    val maven2 = item.getAsJsonObject("maven2")
                    val groupId = maven2?.get("groupId")?.asString ?: item.get("group")?.asString
                    val artifactId = maven2?.get("artifactId")?.asString ?: item.get("name")?.asString
                    val version = maven2?.get("version")?.asString ?: item.get("version")?.asString
                    if (!groupId.isNullOrBlank() && !artifactId.isNullOrBlank()) {
                        MavenDependency(groupId, artifactId, version)
                    } else {
                        null
                    }
                }.distinctBy { "${it.groupId}:${it.artifactId}" }
                parsed.takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
        }

        private fun executeSearchRequest(
            url: URL,
            importName: String,
            endpoint: SearchEndpoint,
            parser: (String) -> List<MavenDependency>?,
        ): List<MavenDependency>? {
            var attempt = 0
            while (attempt < SOLR_MAX_ATTEMPTS) {
                attempt += 1
                try {
                    val connection = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        setRequestProperty("User-Agent", "IntelliJ-Maven-Resolver")
                        connectTimeout = SOLR_CONNECT_TIMEOUT_MS
                        readTimeout = SOLR_READ_TIMEOUT_MS
                    }
                    val responseCode = connection.responseCode
                    if (responseCode != HttpURLConnection.HTTP_OK) {
                        markNetworkFailure(
                            source = "${endpoint.source} search",
                            responseCode = responseCode,
                            details = "HTTP $responseCode for $importName",
                        )
                        return null
                    }
                    connection.inputStream.use { stream ->
                        return parser(stream.bufferedReader().readText())
                    }
                } catch (timeout: SocketTimeoutException) {
                    markNetworkFailure("${endpoint.source} search", details = "Timeout for $importName")
                } catch (io: IOException) {
                    markNetworkFailure("${endpoint.source} search", details = io.message)
                }
                if (attempt < SOLR_MAX_ATTEMPTS) {
                    sleepBeforeRetry(attempt)
                }
            }
            return null
        }

        private fun buildGroupHints(segments: List<String>): List<String> {
            val hints = linkedSetOf<String>()
            for (size in segments.size downTo 2) {
                hints += segments.take(size).joinToString(".")
            }
            return hints.toList()
        }

        private fun buildArtifactHints(segments: List<String>): List<String> {
            val hints = linkedSetOf<String>()
            val tail = segments.drop(1)
            val maxTailSize = minOf(4, tail.size)
            for (size in maxTailSize downTo 1) {
                val suffix = tail.takeLast(size).joinToString("-")
                hints += suffix
                if (segments.size >= 2) {
                    hints += "${segments[1]}-$suffix"
                }
            }
            hints += segments.joinToString("-")
            return hints.toList()
        }

        private fun executeMavenCentralRequest(
            solrSelectBase: String,
            query: String,
            importName: String,
            rows: Int = 20,
            core: String? = null,
        ): List<MavenDependency>? {
            val encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
            val coreSuffix = core?.takeIf { it.isNotBlank() }?.let {
                "&core=${URLEncoder.encode(it, StandardCharsets.UTF_8.toString())}"
            }.orEmpty()
            val url = URL("$solrSelectBase?q=$encodedQuery&rows=$rows&wt=json$coreSuffix")
            var attempt = 0
            while (attempt < SOLR_MAX_ATTEMPTS) {
                attempt += 1
                try {
                    val connection = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        setRequestProperty("User-Agent", "IntelliJ-Maven-Resolver")
                        connectTimeout = SOLR_CONNECT_TIMEOUT_MS
                        readTimeout = SOLR_READ_TIMEOUT_MS
                    }
                    val responseCode = connection.responseCode
                    if (responseCode != HttpURLConnection.HTTP_OK) {
                        markNetworkFailure(
                            source = "Repository search",
                            responseCode = responseCode,
                            details = "HTTP $responseCode for $importName",
                        )
                        updateStatus("Maven Central returned HTTP $responseCode for $importName.")
                        return null
                    }
                    connection.inputStream.use { stream ->
                        val response = stream.bufferedReader().readText()
                        return parseMavenCentralResponse(response)
                    }
                } catch (timeout: SocketTimeoutException) {
                    markNetworkFailure("Repository search", details = "Timeout for $importName")
                    updateStatus("Maven Central timeout for $importName (attempt $attempt/$SOLR_MAX_ATTEMPTS).")
                } catch (io: IOException) {
                    markNetworkFailure("Repository search", details = io.message)
                    updateStatus("Maven Central request failed for $importName: ${io.message} (attempt $attempt/$SOLR_MAX_ATTEMPTS).")
                }
                if (attempt < SOLR_MAX_ATTEMPTS) {
                    sleepBeforeRetry(attempt)
                }
            }
            return null
        }

        private fun sleepBeforeRetry(attempt: Int) {
            try {
                Thread.sleep(SOLR_RETRY_BACKOFF_MS * attempt)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        private fun parseMavenCentralResponse(response: String): List<MavenDependency>? {
            return try {
                val root = JsonParser.parseString(response).asJsonObject
                val docs = root.getAsJsonObject("response")?.getAsJsonArray("docs") ?: return null
                val results = docs.mapNotNull { element ->
                    val doc = element.asJsonObject
                    val groupId = doc.get("g")?.asString
                    val artifactId = doc.get("a")?.asString
                    val version = doc.get("latestVersion")?.asString ?: doc.get("v")?.asString
                    if (groupId != null && artifactId != null) {
                        MavenDependency(groupId, artifactId, version)
                    } else {
                        null
                    }
                }
                results.takeIf { it.isNotEmpty() }
            } catch (ex: Exception) {
                updateStatus("Failed to parse Maven Central response: ${ex.message}")
                null
            }
        }

        private fun parseMavenCentralGavVersions(response: String): List<String> {
            return try {
                val root = JsonParser.parseString(response).asJsonObject
                val docs = root.getAsJsonObject("response")?.getAsJsonArray("docs") ?: return emptyList()
                docs.mapNotNull { element ->
                    element.asJsonObject.get("v")?.asString?.trim()?.takeIf { it.isNotEmpty() }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        private fun parseMavenCentralGavArtifacts(response: String): List<MavenDependency> {
            return try {
                val root = JsonParser.parseString(response).asJsonObject
                val docs = root.getAsJsonObject("response")?.getAsJsonArray("docs") ?: return emptyList()
                docs.mapNotNull { element ->
                    val doc = element.asJsonObject
                    val groupId = doc.get("g")?.asString?.trim()
                    val artifactId = doc.get("a")?.asString?.trim()
                    val version = doc.get("v")?.asString?.trim()
                    if (groupId.isNullOrBlank() || artifactId.isNullOrBlank()) {
                        null
                    } else {
                        MavenDependency(groupId, artifactId, version)
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        private fun analyzeUnresolvedDependencyMismatches(
            unresolvedImports: List<String>,
            importToDependency: Map<String, MavenDependency>,
            declaredDependencyKeys: Set<String>,
        ): Map<String, List<String>> {
            if (unresolvedImports.isEmpty()) return emptyMap()
            val localRepo = LocalMavenRepositoryResolver.resolveRepositoryRoot(project)
            val allVersionsCache = mutableMapOf<String, List<String>>()
            val classVersionsCache = mutableMapOf<String, List<String>>()
            val classArtifactsCache = mutableMapOf<String, List<MavenDependency>>()
            val recommendations = linkedMapOf<String, List<String>>()
            for (fqcn in unresolvedImports) {
                val dependency = importToDependency[fqcn] ?: continue
                if (fqcn.endsWith(".*")) continue
                val key = "${dependency.groupId}:${dependency.artifactId}"
                if (key !in declaredDependencyKeys) continue
                val classVersionKey = "$key|$fqcn"
                val classArtifactKey = "${dependency.groupId}|$fqcn"
                val snapshot = ArtifactEvolutionSnapshot(
                    allVersions = allVersionsCache.getOrPut(key) {
                        queryArtifactVersionsFromMavenCentral(dependency.groupId, dependency.artifactId)
                    },
                    classVersions = classVersionsCache.getOrPut(classVersionKey) {
                        queryClassVersionsFromMavenCentral(
                            groupId = dependency.groupId,
                            artifactId = dependency.artifactId,
                            fullyQualifiedClass = fqcn,
                        )
                    },
                    alternativeArtifacts = classArtifactsCache.getOrPut(classArtifactKey) {
                        queryArtifactsForClassWithinGroupFromMavenCentral(
                            groupId = dependency.groupId,
                            fullyQualifiedClass = fqcn,
                        )
                    },
                    relocatedCandidates = LocalMavenRepositoryResolver.findClassCandidatesInArtifact(
                        repositoryRoot = localRepo,
                        dependency = dependency,
                        simpleClassName = fqcn.substringAfterLast('.', missingDelimiterValue = fqcn),
                    ),
                )
                val options = buildCorrectiveActionOptions(fqcn, dependency, snapshot)
                if (options.isNotEmpty()) {
                    recommendations[fqcn] = options
                }
            }
            return recommendations
        }

        private fun buildCorrectiveActionOptions(
            fqcn: String,
            dependency: MavenDependency,
            snapshot: ArtifactEvolutionSnapshot,
        ): List<String> {
            val options = mutableListOf<String>()
            val coordinate = "${dependency.groupId}:${dependency.artifactId}"
            val versionsWithClass = snapshot.classVersions.distinct().sortedWith(LocalMavenRepositoryResolver::compareVersions)
            val allVersions = snapshot.allVersions.distinct().sortedWith(LocalMavenRepositoryResolver::compareVersions)
            if (versionsWithClass.isNotEmpty()) {
                val currentVersion = dependency.version?.trim().orEmpty()
                val mismatch = currentVersion.isBlank() || currentVersion !in versionsWithClass
                if (mismatch) {
                    val versionRange = "${versionsWithClass.first()} .. ${versionsWithClass.last()}"
                    options += "Option A: switch `$coordinate` to a class-compatible version range ($versionRange)."
                }
            } else if (allVersions.isNotEmpty()) {
                options += "Option A: class not found for `$coordinate` across inspected versions (${allVersions.first()} .. ${allVersions.last()}); API may be removed."
            }

            val moduleCandidates = snapshot.alternativeArtifacts
                .asSequence()
                .filter { it.artifactId != dependency.artifactId }
                .distinctBy { "${it.groupId}:${it.artifactId}" }
                .take(3)
                .toList()
            if (moduleCandidates.isNotEmpty()) {
                val modules = moduleCandidates.joinToString(", ") { "${it.groupId}:${it.artifactId}" }
                options += "Option B: add module dependency containing `$fqcn` (e.g. $modules)."
            }

            val relocated = selectRelocatedImportCandidate(fqcn, snapshot.relocatedCandidates)
            if (!relocated.isNullOrBlank() && relocated != fqcn) {
                options += "Option C: update import from `$fqcn` to `$relocated`."
            }
            return options
        }

        private fun queryArtifactVersionsFromMavenCentral(groupId: String, artifactId: String): List<String> {
            val query = "g:\"$groupId\" AND a:\"$artifactId\""
            val response = executeMavenCentralRawRequest(query, rows = 200, core = "gav", importName = "$groupId:$artifactId")
                ?: return emptyList()
            return parseMavenCentralGavVersions(response)
        }

        private fun queryClassVersionsFromMavenCentral(
            groupId: String,
            artifactId: String,
            fullyQualifiedClass: String,
        ): List<String> {
            val query = "g:\"$groupId\" AND a:\"$artifactId\" AND fc:\"$fullyQualifiedClass\""
            val response = executeMavenCentralRawRequest(
                query = query,
                rows = 200,
                core = "gav",
                importName = fullyQualifiedClass,
            ) ?: return emptyList()
            return parseMavenCentralGavVersions(response)
        }

        private fun queryArtifactsForClassWithinGroupFromMavenCentral(
            groupId: String,
            fullyQualifiedClass: String,
        ): List<MavenDependency> {
            val query = "g:\"$groupId\" AND fc:\"$fullyQualifiedClass\""
            val response = executeMavenCentralRawRequest(
                query = query,
                rows = 200,
                core = "gav",
                importName = fullyQualifiedClass,
            ) ?: return emptyList()
            return parseMavenCentralGavArtifacts(response)
        }

        private fun executeMavenCentralRawRequest(
            query: String,
            rows: Int,
            core: String,
            importName: String,
        ): String? {
            val encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8.toString())
            val encodedCore = URLEncoder.encode(core, StandardCharsets.UTF_8.toString())
            val url = URL("$MAVEN_CENTRAL_SOLR_BASE?q=$encodedQuery&rows=$rows&wt=json&core=$encodedCore")
            var attempt = 0
            while (attempt < SOLR_MAX_ATTEMPTS) {
                attempt += 1
                try {
                    val connection = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        setRequestProperty("User-Agent", "IntelliJ-Maven-Resolver")
                        connectTimeout = SOLR_CONNECT_TIMEOUT_MS
                        readTimeout = SOLR_READ_TIMEOUT_MS
                    }
                    val responseCode = connection.responseCode
                    if (responseCode != HttpURLConnection.HTTP_OK) {
                        markNetworkFailure(
                            source = "Repository reverse lookup",
                            responseCode = responseCode,
                            details = "HTTP $responseCode for $importName",
                        )
                        return null
                    }
                    return connection.inputStream.use { stream ->
                        stream.bufferedReader().readText()
                    }
                } catch (timeout: SocketTimeoutException) {
                    markNetworkFailure("Repository reverse lookup", details = "Timeout for $importName")
                } catch (io: IOException) {
                    markNetworkFailure("Repository reverse lookup", details = io.message)
                }
                if (attempt < SOLR_MAX_ATTEMPTS) {
                    sleepBeforeRetry(attempt)
                }
            }
            return null
        }

        private fun fallbackDependencyForImport(
            fullyQualifiedClass: String,
            localRepo: File,
            metadataBases: List<String>,
            latestVersionCache: ConcurrentHashMap<String, String>,
            latestVersionMisses: MutableSet<String>,
        ): MavenDependency? {
            if (fullyQualifiedClass.endsWith(".*")) return null
            val mapped = WELL_KNOWN_PACKAGE_COORDINATES.entries
                .firstOrNull { (pkgPrefix, _) -> fullyQualifiedClass.startsWith("$pkgPrefix.") }
                ?.value
                ?: return null
            val dependency = MavenDependency(
                groupId = mapped.first,
                artifactId = mapped.second,
                version = null,
            )
            val latestVersion = fetchLatestVersion(
                dependency = dependency,
                localRepo = localRepo,
                metadataBases = metadataBases,
                latestVersionCache = latestVersionCache,
                latestVersionMisses = latestVersionMisses,
            )
            updateStatus("Applied package mapping for $fullyQualifiedClass -> ${dependency.groupId}:${dependency.artifactId}.")
            return latestVersion?.let { dependency.copy(version = it) } ?: dependency
        }

        private fun selectBestDependency(
            fullyQualifiedClass: String,
            candidates: List<MavenDependency>
        ): MavenDependency? {
            val packageName = fullyQualifiedClass.substringBeforeLast('.', "")
            if (packageName.isBlank()) return null
            val packageSegments = packageName.split('.')
            val className = fullyQualifiedClass.substringAfterLast('.').lowercase()
            val packageHint = packageSegments.take(2).joinToString(".")
            val packageTail = packageSegments.lastOrNull()?.lowercase().orEmpty()
            val dedupedCandidates = candidates.distinctBy { "${it.groupId}:${it.artifactId}" }
            val ranked = dedupedCandidates.map { candidate ->
                val group = candidate.groupId
                val artifact = candidate.artifactId.lowercase()
                val groupPrefixSegments = commonPrefixSegmentCount(packageSegments, group.split('.'))
                var score = groupPrefixSegments * 20
                if (packageName.startsWith(group)) score += 50
                if (group.startsWith("$packageHint.")) score += 20
                if (artifact.contains(className)) score += 30
                if (packageTail.isNotEmpty() && artifact.contains(packageTail)) score += 20
                if (
                    artifact.endsWith("-bom") ||
                    artifact.contains("parent") ||
                    artifact.contains("plugin")
                ) {
                    score -= 25
                }
                candidate to score
            }
            return ranked.maxByOrNull { it.second }?.first
        }

        private fun commonPrefixSegmentCount(left: List<String>, right: List<String>): Int {
            val max = minOf(left.size, right.size)
            var idx = 0
            while (idx < max && left[idx] == right[idx]) {
                idx += 1
            }
            return idx
        }


        private fun fetchLatestVersion(
            dependency: MavenDependency,
            localRepo: File,
            metadataBases: List<String>,
            latestVersionCache: ConcurrentHashMap<String, String>,
            latestVersionMisses: MutableSet<String>,
        ): String? {
            val cacheKey = "${dependency.groupId}:${dependency.artifactId}"
            latestVersionCache[cacheKey]?.let { return it }
            if (latestVersionMisses.contains(cacheKey)) return null

            val localVersion = LocalMavenRepositoryResolver.latestInstalledVersion(localRepo, dependency)

            val coordinates = "${dependency.groupId}:${dependency.artifactId}"
            val groupPath = dependency.groupId.replace('.', '/')
            var remote: String? = null
            for (metadataBase in metadataBases) {
                val base = metadataBase.trimEnd('/')
                val url = URL("$base/$groupPath/${dependency.artifactId}/maven-metadata.xml")
                val remoteResponse = executeMetadataRequest(url, coordinates)
                remote = remoteResponse?.let { parseMetadataVersion(it) }
                if (!remote.isNullOrBlank()) break
            }
            val preferred = chooseNewerVersion(localVersion, remote) ?: run {
                val fallbackVersion = dependency.version
                if (fallbackVersion != null) {
                    latestVersionCache[cacheKey] = fallbackVersion
                } else {
                    latestVersionMisses += cacheKey
                }
                return fallbackVersion
            }
            if (LocalMavenRepositoryResolver.isArtifactInstalled(localRepo, dependency, preferred)) {
                latestVersionCache[cacheKey] = preferred
                return preferred
            }
            if (isRemoteVersionAvailable(dependency, preferred, localRepo, metadataBases)) {
                latestVersionCache[cacheKey] = preferred
                return preferred
            }
            val fallback = localVersion ?: dependency.version ?: remote
            if (fallback != null) {
                latestVersionCache[cacheKey] = fallback
            } else {
                latestVersionMisses += cacheKey
            }
            return fallback
        }

        private fun executeMetadataRequest(url: URL, coordinates: String): String? {
            var attempt = 0
            while (attempt < SOLR_MAX_ATTEMPTS) {
                attempt += 1
                try {
                    val connection = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        setRequestProperty("User-Agent", "IntelliJ-Maven-Resolver")
                        connectTimeout = METADATA_CONNECT_TIMEOUT_MS
                        readTimeout = METADATA_READ_TIMEOUT_MS
                    }
                    val responseCode = connection.responseCode
                    if (responseCode != HttpURLConnection.HTTP_OK) {
                        markNetworkFailure(
                            source = "Metadata lookup",
                            responseCode = responseCode,
                            details = "HTTP $responseCode for $coordinates",
                        )
                        updateStatus("Metadata HTTP $responseCode for $coordinates.")
                        return null
                    }
                    return connection.inputStream.use { stream ->
                        stream.bufferedReader().readText()
                    }
                } catch (timeout: SocketTimeoutException) {
                    markNetworkFailure("Metadata lookup", details = "Timeout for $coordinates")
                    updateStatus("Metadata timeout for $coordinates (attempt $attempt/$SOLR_MAX_ATTEMPTS).")
                } catch (io: IOException) {
                    markNetworkFailure("Metadata lookup", details = io.message)
                    updateStatus("Metadata request failed for $coordinates: ${io.message} (attempt $attempt/$SOLR_MAX_ATTEMPTS).")
                }
                if (attempt < SOLR_MAX_ATTEMPTS) {
                    sleepBeforeRetry(attempt)
                }
            }
            return null
        }

        private fun isRemoteVersionAvailable(
            dependency: MavenDependency,
            version: String,
            localRepo: File,
            metadataBases: List<String>,
        ): Boolean {
            if (LocalMavenRepositoryResolver.isArtifactInstalled(localRepo, dependency, version)) {
                return true
            }
            val groupPath = dependency.groupId.replace('.', '/')
            val artifactId = dependency.artifactId
            for (metadataBase in metadataBases) {
                val base = metadataBase.trimEnd('/')
                val url = URL("$base/$groupPath/$artifactId/$version/$artifactId-$version.pom")
                var attempt = 0
                while (attempt < 2) {
                    attempt += 1
                    try {
                        val connection = (url.openConnection() as HttpURLConnection).apply {
                            requestMethod = "HEAD"
                            setRequestProperty("User-Agent", "IntelliJ-Maven-Resolver")
                            connectTimeout = METADATA_CONNECT_TIMEOUT_MS
                            readTimeout = METADATA_READ_TIMEOUT_MS
                        }
                        if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                            return true
                        }
                        markNetworkFailure(
                            source = "Artifact availability check",
                            responseCode = connection.responseCode,
                            details = "HTTP ${connection.responseCode} for $artifactId:$version",
                        )
                    } catch (timeout: SocketTimeoutException) {
                        markNetworkFailure("Artifact availability check", details = "Timeout for $artifactId:$version")
                        updateStatus("Metadata check timeout for $artifactId:$version.")
                    } catch (io: IOException) {
                        markNetworkFailure("Artifact availability check", details = io.message)
                        updateStatus("Metadata check failed for $artifactId:$version: ${io.message}")
                    }
                    if (attempt < 2) {
                        sleepBeforeRetry(attempt)
                    }
                }
            }
            return false
        }

        private fun parseMetadataVersion(metadata: String): String? {
            val release = Regex("<release>([^<]+)</release>").find(metadata)?.groupValues?.getOrNull(1)
            val latest = Regex("<latest>([^<]+)</latest>").find(metadata)?.groupValues?.getOrNull(1)
            return chooseNewerVersion(release, latest)
        }

        private fun chooseNewerVersion(local: String?, remote: String?): String? {
            if (local == null) return remote
            if (remote == null) return local
            return if (LocalMavenRepositoryResolver.compareVersions(remote, local) >= 0) remote else local
        }

        private fun findPomXml(project: Project): VirtualFile? = findPomXmlFiles(project).firstOrNull()

        private fun findPomXmlFiles(project: Project): List<VirtualFile> {
            return ReadAction.compute<List<VirtualFile>, RuntimeException> {
                val scope = GlobalSearchScope.projectScope(project)
                FilenameIndex.getFilesByName(project, "pom.xml", scope)
                    .mapNotNull { it.virtualFile }
                    .distinctBy { normalizePomPath(it.path) }
                    .sortedBy { normalizePomPath(it.path) }
            }
        }

        private fun findNearestPomPath(sourceFilePath: String, projectBasePath: String?): String? {
            val sourceFile = File(sourceFilePath)
            var currentDir = sourceFile.parentFile ?: return null
            val projectBaseDir = projectBasePath?.let(::File)?.canonicalFile
            while (true) {
                val pomCandidate = File(currentDir, "pom.xml")
                if (pomCandidate.isFile) {
                    return normalizePomPath(pomCandidate.absolutePath)
                }
                val parent = currentDir.parentFile ?: break
                if (projectBaseDir != null && currentDir.canonicalFile == projectBaseDir) {
                    break
                }
                currentDir = parent
            }
            return null
        }

        private fun buildImportToPomPaths(
            unresolvedImportLocations: List<UnresolvedImportLocation>,
            fallbackPomPaths: List<String>,
        ): Map<String, Set<String>> {
            val fallback = fallbackPomPaths.firstOrNull()?.let { setOf(normalizePomPath(it)) }.orEmpty()
            return unresolvedImportLocations
                .groupBy { it.fqName }
                .mapValues { (_, locations) ->
                    val locatedPoms = locations.mapNotNull { it.ownerPomPath?.let(::normalizePomPath) }.toSet()
                    if (locatedPoms.isNotEmpty()) locatedPoms else fallback
                }
        }

        private fun resolvePomFilesForReportRow(row: ResolutionReportRow): List<VirtualFile> {
            val fallbackPom = findPomXml(project)
            val pathTargets = row.targetPomPaths
                .asSequence()
                .map(::normalizePomPath)
                .mapNotNull(::findPomFileByPath)
                .distinctBy { normalizePomPath(it.path) }
                .toList()
            return if (pathTargets.isNotEmpty()) pathTargets else listOfNotNull(fallbackPom)
        }

        private fun findPomFileByPath(path: String): VirtualFile? =
            LocalFileSystem.getInstance().refreshAndFindFileByIoFile(File(path))

        private fun addDependenciesToPom(
            project: Project,
            pomFile: VirtualFile,
            dependencies: Set<MavenDependency>
        ): List<MavenDependency> {
            val psiFile = ReadAction.compute<XmlFile?, RuntimeException> {
                PsiManager.getInstance(project).findFile(pomFile) as? XmlFile
            } ?: return emptyList()
            val settings = ReadAction.compute<DemoPluginSettingsState, RuntimeException> {
                DemoPluginProjectSettings.getInstance(project).state
            }
            val mavenSettingsFiles = if (settings.useLocalSettingsXml) resolveMavenSettingsFiles(project) else null
            val metadataBases = if (settings.useLocalSettingsXml) {
                buildRepositoryBasesFromSettingsXml(mavenSettingsFiles)
            } else {
                defaultMetadataBases(settings)
            }
            val localRepo = LocalMavenRepositoryResolver.resolveRepositoryRoot(project)
            val latestVersionCache = ConcurrentHashMap<String, String>()
            val latestVersionMisses = ConcurrentHashMap.newKeySet<String>()
            val dependenciesForPom = dependencies.map { dependency ->
                val latestVersion = fetchLatestVersion(
                    dependency = dependency,
                    localRepo = localRepo,
                    metadataBases = metadataBases,
                    latestVersionCache = latestVersionCache,
                    latestVersionMisses = latestVersionMisses,
                )
                latestVersion?.let { dependency.copy(version = it) } ?: dependency
            }.toSet()
            val addedDependencies = mutableListOf<MavenDependency>()
            WriteCommandAction.runWriteCommandAction(project, "Add Maven Dependencies", null, Runnable {
                val rootTag = psiFile.rootTag ?: return@Runnable
                val namespace = rootTag.namespace
                val dependenciesTag = rootTag.findFirstSubTag("dependencies")
                    ?: rootTag.addSubTag(rootTag.createChildTag("dependencies", namespace, null, false), false)
                val factory = XmlElementFactory.getInstance(project)
                normalizeDependencyTags(dependenciesTag, factory)
                val existing = dependenciesTag.findSubTags("dependency").mapNotNull { dependencyTag ->
                    val groupId = dependencyTag.findFirstSubTag("groupId")?.value?.text
                    val artifactId = dependencyTag.findFirstSubTag("artifactId")?.value?.text
                    if (groupId != null && artifactId != null) "$groupId:$artifactId" else null
                }.toSet()

                for (dependency in dependenciesForPom) {
                    val key = "${dependency.groupId}:${dependency.artifactId}"
                    if (existing.contains(key)) continue
                    val versionTag = dependency.version?.let { "<version>$it</version>" } ?: ""
                    val scopeTag = "<scope>${dependency.scope}</scope>"
                    val dependencyTag = factory.createTagFromText(
                        "<dependency><groupId>${dependency.groupId}</groupId>" +
                            "<artifactId>${dependency.artifactId}</artifactId>" +
                            versionTag +
                            scopeTag +
                            "</dependency>"
                    )
                    dependenciesTag.addSubTag(dependencyTag, false)
                    addedDependencies += dependency
                }
            })
            return addedDependencies
        }

        private fun addDependenciesToPoms(
            project: Project,
            pomFiles: List<VirtualFile>,
            importToDependency: Map<String, MavenDependency>,
            importToPomPaths: Map<String, Set<String>>,
        ): Map<String, List<MavenDependency>> {
            if (pomFiles.isEmpty()) return emptyMap()
            val pomByPath = pomFiles.associateBy { normalizePomPath(it.path) }
            val dependenciesByPomPath = mutableMapOf<String, MutableSet<MavenDependency>>()
            for ((importName, dependency) in importToDependency) {
                val targets = importToPomPaths[importName].orEmpty()
                if (targets.isEmpty()) continue
                for (pomPath in targets) {
                    dependenciesByPomPath.getOrPut(normalizePomPath(pomPath)) { linkedSetOf() }.add(dependency)
                }
            }
            val addedByPom = linkedMapOf<String, List<MavenDependency>>()
            for ((pomPath, dependencies) in dependenciesByPomPath) {
                if (dependencies.isEmpty()) continue
                val pomFile = pomByPath[pomPath] ?: findPomFileByPath(pomPath) ?: continue
                val added = addDependenciesToPom(project, pomFile, dependencies)
                if (added.isNotEmpty()) {
                    addedByPom[pomPath] = added
                }
            }
            return addedByPom
        }

        private fun removeDependencyFromPom(
            project: Project,
            pomFile: VirtualFile,
            dependency: MavenDependency,
        ): Boolean {
            val psiFile = ReadAction.compute<XmlFile?, RuntimeException> {
                PsiManager.getInstance(project).findFile(pomFile) as? XmlFile
            } ?: return false
            val removed = booleanArrayOf(false)
            WriteCommandAction.runWriteCommandAction(project, "Remove Maven Dependency", null, Runnable {
                val rootTag = psiFile.rootTag ?: return@Runnable
                for (dependenciesTag in rootTag.findSubTags("dependencies")) {
                    val matches = dependenciesTag.findSubTags("dependency").filter { dependencyTag ->
                        val groupId = dependencyTag.findFirstSubTag("groupId")?.value?.text?.trim().orEmpty()
                        val artifactId = dependencyTag.findFirstSubTag("artifactId")?.value?.text?.trim().orEmpty()
                        groupId == dependency.groupId && artifactId == dependency.artifactId
                    }
                    matches.forEach { it.delete() }
                    if (matches.isNotEmpty()) {
                        removed[0] = true
                    }
                }
            })
            if (removed[0]) {
                FileDocumentManager.getInstance().saveAllDocuments()
            }
            return removed[0]
        }

        private fun readDeclaredDependencyKeysFromPom(pomFile: VirtualFile): Set<String> {
            return ReadAction.compute<Set<String>, RuntimeException> {
                val psiFile = PsiManager.getInstance(project).findFile(pomFile) as? XmlFile ?: return@compute emptySet()
                val rootTag = psiFile.rootTag ?: return@compute emptySet()
                rootTag.findSubTags("dependencies")
                    .asSequence()
                    .flatMap { dependenciesTag -> dependenciesTag.findSubTags("dependency").asSequence() }
                    .mapNotNull { dependencyTag ->
                        val groupId = dependencyTag.findFirstSubTag("groupId")?.value?.text?.trim().orEmpty()
                        val artifactId = dependencyTag.findFirstSubTag("artifactId")?.value?.text?.trim().orEmpty()
                        if (groupId.isBlank() || artifactId.isBlank()) null else "$groupId:$artifactId"
                    }
                    .toSet()
            }
        }

        private fun readDeclaredDependencyKeysByPomFiles(): Map<String, Set<String>> {
            val pomFiles = findPomXmlFiles(project)
            return pomFiles.associate { normalizePomPath(it.path) to readDeclaredDependencyKeysFromPom(it) }
        }

        private fun isDependencyDeclaredInAllTargetPoms(
            dependency: MavenDependency,
            targetPomPaths: List<String>,
            declaredDependencyKeysByPom: Map<String, Set<String>>,
        ): Boolean {
            if (targetPomPaths.isEmpty()) return false
            val key = "${dependency.groupId}:${dependency.artifactId}"
            return targetPomPaths.all { pomPath ->
                key in declaredDependencyKeysByPom[normalizePomPath(pomPath)].orEmpty()
            }
        }

        private fun normalizePomPath(path: String): String = path.replace('\\', '/')

        private fun isPomXmlPath(path: String): Boolean =
            normalizePomPath(path).endsWith("/pom.xml", ignoreCase = true)

        private fun normalizeDependencyTags(dependenciesTag: XmlTag, factory: XmlElementFactory) {
            val childTags = listOf("groupId", "artifactId", "version", "scope")
            for (dependencyTag in dependenciesTag.findSubTags("dependency")) {
                for (tagName in childTags) {
                    val tag = dependencyTag.findFirstSubTag(tagName) ?: continue
                    if (tag.getAttribute("xmlns") != null) {
                        tag.setAttribute("xmlns", null)
                    }
                }
                if (dependencyTag.findFirstSubTag("scope") == null) {
                    dependencyTag.addSubTag(factory.createTagFromText("<scope>compile</scope>"), false)
                }
            }
        }

        /**
         * Populates ~/.m2 for [dependencies] via `dependency:get` (direct artifacts only).
         * IDE Maven import in step 6 resolves the full graph from pom.xml.
         */
        private data class MavenCliPlan(
            val workDir: File,
            val pomFileName: String,
            val mvn: List<String>,
            val settingsArgs: List<String>,
            val tempFilesToDelete: List<File> = emptyList(),
        )

        private fun downloadDependenciesViaMavenCli(
            project: Project,
            pomFile: VirtualFile,
            dependencies: List<MavenDependency>,
            indicator: ProgressIndicator,
        ): Boolean {
            if (dependencies.isEmpty()) return true
            val plan = ReadAction.compute<MavenCliPlan?, RuntimeException> {
                if (!pomFile.isValid) return@compute null
                val path = pomFile.path
                val workDir = File(path).parentFile ?: return@compute null
                val mvn = findMavenExecutable(project) ?: return@compute null
                val pluginSettings = DemoPluginProjectSettings.getInstance(project).state
                val (settingsArgs, tempFilesToDelete) = if (pluginSettings.useLocalSettingsXml) {
                    val settingsFiles = resolveMavenSettingsFiles(project)
                    buildMavenSettingsArgs(settingsFiles) to emptyList()
                } else {
                    val isolatedSettings = createIsolatedMavenSettingsFiles() ?: return@compute null
                    buildMavenSettingsArgs(isolatedSettings) to listOfNotNull(
                        isolatedSettings.userSettings,
                        isolatedSettings.globalSettings,
                    )
                }
                MavenCliPlan(workDir, File(path).name, mvn, settingsArgs, tempFilesToDelete)
            } ?: return false

            val localRepo = LocalMavenRepositoryResolver.resolveRepositoryRoot(project)
            val toDownload = dependencies.filter { dependency ->
                val version = dependency.version
                !version.isNullOrBlank() &&
                    !LocalMavenRepositoryResolver.isArtifactInstalled(localRepo, dependency, version)
            }
            val skippedNoVersion = dependencies.count { it.version.isNullOrBlank() }
            val skippedLocal = dependencies.size - skippedNoVersion - toDownload.size
            if (skippedNoVersion > 0) {
                updateStatus(
                    formatStepMessage(
                        5,
                        "$STEP_5 $skippedNoVersion dependencies skipped (no version); Maven sync will resolve them.",
                    ),
                )
            }
            if (skippedLocal > 0) {
                updateStatus(
                    formatStepMessage(
                        5,
                        "$STEP_5 $skippedLocal dependencies already in local repository; skipping download.",
                    ),
                )
            }
            if (toDownload.isEmpty()) {
                updateStatus(
                    formatStepMessage(
                        5,
                        "$STEP_5 No downloads required; all dependencies are already available.",
                    ),
                )
                return true
            }

            var processed = 0
            var allOk = true
            try {
                for (dependency in toDownload) {
                    if (indicator.isCanceled) return false
                    processed += 1
                    val coordinates = "${dependency.groupId}:${dependency.artifactId}:${dependency.version}"
                    indicator.text2 = coordinates
                    indicator.fraction = processed.toDouble() / toDownload.size.coerceAtLeast(1)
                    updateStatus(
                        formatStepMessage(
                            5,
                            "$STEP_5 Downloading $coordinates (${processed}/${toDownload.size})...",
                        ),
                    )
                    val ok = runMavenCliGoal(
                        plan,
                        listOf(
                            "dependency:get",
                            "-Dartifact=$coordinates",
                            "-Dtransitive=false",
                        ),
                    )
                    if (!ok) allOk = false
                }
            } finally {
                plan.tempFilesToDelete.forEach { runCatching { it.delete() } }
            }
            return allOk
        }

        private fun runMavenCliGoal(plan: MavenCliPlan, goalArgs: List<String>, timeoutMinutes: Long = 3): Boolean {
            val cmd = buildList {
                addAll(plan.mvn)
                add("-f")
                add(plan.pomFileName)
                add("-B")
                addAll(plan.settingsArgs)
                addAll(goalArgs)
            }
            return try {
                val process = ProcessBuilder(cmd)
                    .directory(plan.workDir)
                    .redirectErrorStream(true)
                    .start()
                drainProcessOutput(process)
                val finished = process.waitFor(timeoutMinutes, TimeUnit.MINUTES)
                if (!finished) {
                    process.destroyForcibly()
                    false
                } else {
                    process.exitValue() == 0
                }
            } catch (_: Exception) {
                false
            }
        }

        private fun drainProcessOutput(process: Process) {
            Thread(
                {
                    try {
                        process.inputStream.bufferedReader().use { it.readText() }
                    } catch (_: IOException) {
                        // Ignore read errors while Maven is running.
                    }
                },
                "demo-maven-cli-output",
            ).apply {
                isDaemon = true
                start()
            }
        }

        private fun findMavenExecutable(project: Project): List<String>? {
            val manager = MavenProjectsManager.getInstance(project)
            val home = try {
                manager.generalSettings.mavenHome?.trim().orEmpty()
            } catch (_: Throwable) {
                ""
            }
            if (home.isNotEmpty() && !home.equals("Bundled", ignoreCase = true) &&
                !home.contains("wrapper", ignoreCase = true)
            ) {
                val mvnCmd = File(home, "bin${File.separator}mvn.cmd")
                val mvnSh = File(home, "bin${File.separator}mvn")
                when {
                    mvnCmd.isFile -> return listOf(mvnCmd.absolutePath)
                    mvnSh.isFile -> return listOf(mvnSh.absolutePath)
                }
            }
            val base = project.basePath?.let { File(it) }
            if (base != null) {
                val w = File(base, "mvnw.cmd")
                val wu = File(base, "mvnw")
                when {
                    w.isFile -> return listOf(w.absolutePath)
                    wu.isFile -> return listOf(wu.absolutePath)
                }
            }
            return listOf("mvn")
        }

        private fun buildMavenSettingsArgs(files: MavenSettingsFiles): List<String> {
            val args = mutableListOf<String>()
            files.userSettings?.let {
                args += "-s"
                args += it.absolutePath
            }
            files.globalSettings?.let {
                args += "-gs"
                args += it.absolutePath
            }
            return args
        }

        private fun createIsolatedMavenSettingsFiles(): MavenSettingsFiles? {
            val content = """
                <settings xmlns="http://maven.apache.org/SETTINGS/1.0.0"
                          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                          xsi:schemaLocation="http://maven.apache.org/SETTINGS/1.0.0 https://maven.apache.org/xsd/settings-1.0.0.xsd">
                </settings>
            """.trimIndent()
            return try {
                val user = File.createTempFile("demo-maven-user-", ".xml").apply {
                    writeText(content)
                    deleteOnExit()
                }
                val global = File.createTempFile("demo-maven-global-", ".xml").apply {
                    writeText(content)
                    deleteOnExit()
                }
                MavenSettingsFiles(userSettings = user, globalSettings = global)
            } catch (_: IOException) {
                null
            }
        }

        private fun waitForIndexingAndBuild(
            project: Project,
            unresolvedImportNames: List<String>,
            importToDependency: Map<String, MavenDependency>,
            importToPomPaths: Map<String, Set<String>>,
            addedDependencies: List<MavenDependency>,
            downloadsOk: Boolean
        ) {
            DumbService.getInstance(project).runWhenSmart {
                ApplicationManager.getApplication().invokeLater {
                    if (project.isDisposed) return@invokeLater
                    updateStatus("Post-refresh: indexing sources and building project...")
                    ProjectTaskManager.getInstance(project)
                        .buildAllModules()
                        .onSuccess {
                            ApplicationManager.getApplication().executeOnPooledThread {
                                if (project.isDisposed) return@executeOnPooledThread
                                verifyImportsResolved(
                                    project,
                                    unresolvedImportNames,
                                    importToDependency,
                                    importToPomPaths,
                                    addedDependencies,
                                    downloadsOk,
                                )
                            }
                        }
                }
            }
        }

        private fun verifyImportsResolved(
            project: Project,
            unresolvedImportNames: List<String>,
            importToDependency: Map<String, MavenDependency>,
            importToPomPaths: Map<String, Set<String>>,
            addedDependencies: List<MavenDependency>,
            downloadsOk: Boolean
        ) {
            if (DumbService.isDumb(project)) {
                showIndexingStatusAndRefreshWhenSmart()
                return
            }
            val unresolvedImportLocations = try {
                findUnresolvedImportLocations(project, EmptyProgressIndicator(), reportSteps = false)
            } catch (_: IndexNotReadyException) {
                showIndexingStatusAndRefreshWhenSmart()
                return
            }
            var finalUnresolvedImportLocations = unresolvedImportLocations
            var remaining = finalUnresolvedImportLocations.map { it.fqName }.toSet().sorted()
            val rewrittenImportCount = if (remaining.isNotEmpty()) {
                rewriteMovedImports(project, unresolvedImportLocations, importToDependency)
            } else {
                0
            }
            if (rewrittenImportCount > 0) {
                finalUnresolvedImportLocations = try {
                    findUnresolvedImportLocations(project, EmptyProgressIndicator(), reportSteps = false)
                } catch (_: IndexNotReadyException) {
                    showIndexingStatusAndRefreshWhenSmart()
                    return
                }
                remaining = finalUnresolvedImportLocations.map { it.fqName }.toSet().sorted()
                updateStatus("Updated $rewrittenImportCount imports to relocated package paths.")
            }
            latestUnresolvedClassIssues = buildUnresolvedClassIssues(finalUnresolvedImportLocations)
            val affectedFileCount = latestUnresolvedClassIssues.size
            val declaredDependencyKeysByPom = readDeclaredDependencyKeysByPomFiles()
            val declaredDependencyKeys = declaredDependencyKeysByPom.values.flatten().toSet()
            val mismatchRecommendations = if (remaining.isNotEmpty()) {
                analyzeUnresolvedDependencyMismatches(
                    unresolvedImports = remaining,
                    importToDependency = importToDependency,
                    declaredDependencyKeys = declaredDependencyKeys,
                )
            } else {
                emptyMap()
            }
            latestAnalysisReport = AnalysisReport(
                buildGroupedAnalysisRows(
                    unresolvedImportNames = unresolvedImportNames,
                    importToDependency = importToDependency,
                    importToPomPaths = importToPomPaths,
                    declaredDependencyKeysByPom = declaredDependencyKeysByPom,
                    remainingUnresolvedImports = remaining.toSet(),
                    recommendationsByImport = mismatchRecommendations,
                ),
                downloadsOk = downloadsOk,
            )
            updateSummaryCard(
                PROJECT_STATUS_TITLE,
                listOf(
                    if (remaining.isEmpty()) {
                        summarySuccessRow("All imports resolved")
                    } else {
                        summaryErrorRow(
                            "${formatUnresolvedImportFileCounts(remaining.size, affectedFileCount)} still remain",
                            affectedFilesLinkText(remaining.size, affectedFileCount),
                        ) { showUnresolvedIssues() }
                    },
                    if (addedDependencies.isNotEmpty()) {
                        summarySuccessRow("${addedDependencies.size} dependencies added", "View report") { showAnalysisReport() }
                    } else {
                        summaryInfoRow("No new dependencies were added", "View report") { showAnalysisReport() }
                    },
                ),
            )
            if (remaining.isEmpty()) {
                val downloadLine = if (downloadsOk) {
                    "$CHECK Dependencies resolved by Maven"
                } else {
                    "⚠ Maven resolution reported issues (imports are currently resolved)"
                }
                updateStatusMultiline(
                    listOf(
                        "Analysis completed successfully.",
                        "$CHECK Unresolved imports resolved",
                        "$CHECK Maven dependencies added",
                        downloadLine,
                        if (rewrittenImportCount > 0) "$CHECK Updated $rewrittenImportCount relocated imports" else "$CHECK Import paths unchanged",
                        "$CHECK Project reloaded successfully"
                    )
                )
            } else {
                updateStatusMultiline(
                    listOf(
                        "Analysis finished with remaining issues.",
                        if (rewrittenImportCount > 0) "Updated $rewrittenImportCount relocated imports before verification." else "No import relocations were applied.",
                        "Unresolved imports still detected: ${remaining.size}.",
                        "Try Build → Rebuild Project or check the Maven tool window for errors."
                    )
                )
            }
        }

        private fun rewriteMovedImports(
            project: Project,
            unresolvedImportLocations: List<UnresolvedImportLocation>,
            importToDependency: Map<String, MavenDependency>,
        ): Int {
            val importLocations = unresolvedImportLocations
                .asSequence()
                .filter { !it.fqName.endsWith(".*") }
                .groupBy { it.fqName }
            if (importLocations.isEmpty()) return 0
            val localRepo = LocalMavenRepositoryResolver.resolveRepositoryRoot(project)
            val replacements = linkedMapOf<String, String>()
            for ((oldImport, _) in importLocations) {
                val dependency = importToDependency[oldImport] ?: continue
                val simpleClassName = oldImport.substringAfterLast('.', missingDelimiterValue = oldImport).trim()
                if (simpleClassName.isBlank()) continue
                val candidates = LocalMavenRepositoryResolver.findClassCandidatesInArtifact(
                    repositoryRoot = localRepo,
                    dependency = dependency,
                    simpleClassName = simpleClassName,
                )
                val replacement = selectRelocatedImportCandidate(oldImport, candidates) ?: continue
                if (replacement != oldImport) {
                    replacements[oldImport] = replacement
                }
            }
            if (replacements.isEmpty()) return 0

            var rewritten = 0
            WriteCommandAction.runWriteCommandAction(project, "Rewrite Relocated Java Imports", null, Runnable {
                val psiManager = PsiManager.getInstance(project)
                val facade = JavaPsiFacade.getInstance(project)
                val scope = GlobalSearchScope.allScope(project)
                val factory = JavaPsiFacade.getElementFactory(project)
                for ((oldImport, newImport) in replacements) {
                    val psiClass = facade.findClass(newImport, scope) ?: continue
                    val locations = importLocations[oldImport].orEmpty()
                    for (location in locations) {
                        val psiFile = psiManager.findFile(location.ownerFile) as? PsiJavaFile ?: continue
                        val importList = psiFile.importList ?: continue
                        val matchingStatements = importList.allImportStatements.filter { importStatement ->
                            importStatement !is PsiImportStaticStatement &&
                                !importStatement.isOnDemand &&
                                importStatement.importReference?.qualifiedName == oldImport
                        }
                        if (matchingStatements.isEmpty()) continue
                        val alreadyPresent = importList.allImportStatements.any { importStatement ->
                            importStatement !is PsiImportStaticStatement &&
                                !importStatement.isOnDemand &&
                                importStatement.importReference?.qualifiedName == newImport
                        }
                        if (!alreadyPresent) {
                            importList.add(factory.createImportStatement(psiClass))
                        }
                        matchingStatements.forEach { statement ->
                            statement.delete()
                            rewritten += 1
                        }
                    }
                }
            })
            if (rewritten > 0) {
                FileDocumentManager.getInstance().saveAllDocuments()
            }
            return rewritten
        }

        private fun selectRelocatedImportCandidate(oldImport: String, candidates: List<String>): String? {
            val simpleName = oldImport.substringAfterLast('.', missingDelimiterValue = oldImport)
            val oldPackage = oldImport.substringBeforeLast('.', missingDelimiterValue = "")
            val oldSegments = if (oldPackage.isBlank()) emptyList() else oldPackage.split('.')
            return candidates
                .asSequence()
                .filter { candidate -> candidate != oldImport && candidate.endsWith(".$simpleName") }
                .sortedWith(
                    compareByDescending<String> { candidate ->
                        val candidatePackage = candidate.substringBeforeLast('.', missingDelimiterValue = "")
                        val candidateSegments = if (candidatePackage.isBlank()) emptyList() else candidatePackage.split('.')
                        var score = commonPrefixSegmentCount(oldSegments, candidateSegments) * 20
                        if (candidatePackage.contains(".impl.")) score += 8
                        if (candidatePackage.endsWith(".classic")) score += 4
                        score
                    }.thenBy { it.length }.thenBy { it }
                )
                .firstOrNull()
        }

        /**
         * Keeps the background task [indicator] in sync with the tool window label.
         * The label uses [invokeLater]; without a short yield after very fast steps 1–2, EDT runnables
         * can queue and run together after step 3 starts, so steps 1–2 never appear to paint.
         */
        private fun syncAnalysisStep(indicator: ProgressIndicator, message: String) {
            val statusMessage = toStepAwareStatusMessage(message)
            indicator.text = statusMessage
            indicator.text2 = ""
            updateStatus(statusMessage)
            yieldEdtForToolWindowRepaint()
        }

        private fun formatStepMessage(stepNumber: Int, message: String): String =
            "Step $stepNumber/$TOTAL_ANALYSIS_STEPS: $message"

        private fun toStepAwareStatusMessage(message: String): String =
            when (message) {
                STEP_1 -> formatStepMessage(1, STEP_1)
                STEP_2 -> formatStepMessage(2, STEP_2)
                STEP_3 -> formatStepMessage(3, STEP_3)
                STEP_4 -> formatStepMessage(4, STEP_4)
                STEP_5 -> formatStepMessage(5, STEP_5)
                STEP_6 -> formatStepMessage(6, STEP_6)
                else -> message
            }

        private fun yieldEdtForToolWindowRepaint() {
            if (ApplicationManager.getApplication().isDispatchThread) return
            try {
                Thread.sleep(40L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        private fun updateStatus(message: String) {
            ApplicationManager.getApplication().invokeLater {
                statusLabel.text = "<html>${htmlEscape(message)}</html>"
            }
        }

        private fun updateStatusMultiline(lines: List<String>) {
            ApplicationManager.getApplication().invokeLater {
                statusLabel.text = "<html>" + lines.joinToString("<br>") { htmlEscape(it) } + "</html>"
            }
        }

        private fun htmlEscape(text: String): String =
            text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }
}
