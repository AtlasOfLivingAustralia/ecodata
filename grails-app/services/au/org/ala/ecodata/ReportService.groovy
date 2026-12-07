package au.org.ala.ecodata

import au.org.ala.ecodata.Score
import au.org.ala.ecodata.reporting.*
import au.org.ala.web.AuthService
import groovy.util.logging.Slf4j
import org.elasticsearch.action.search.SearchResponse
import org.elasticsearch.action.search.SearchScrollRequest
import org.elasticsearch.client.RequestOptions
import org.elasticsearch.core.TimeValue
import org.elasticsearch.search.SearchHit
import org.springframework.context.MessageSource

import static au.org.ala.ecodata.ElasticIndex.HOMEPAGE_INDEX
/**
 * The ReportService aggregates and returns output scores.
 * It is also responsible for managing Reports submitted by users.
 */
@Slf4j
class ReportService {
    static final String MU = 'managementUnit', ORG = 'organisation'

    ActivityService activityService
    ElasticSearchService elasticSearchService
    ProjectService projectService
    SiteService siteService
    OutputService outputService
    MetadataService metadataService
    UserService userService
    AuthService authService
    DownloadService downloadService
    ManagementUnitService managementUnitService
    OrganisationService organisationService
    MessageSource messageSource

    def findScoresByLabel(List labels) {
        Score.findAllByLabelInList(labels)
    }

    def findScoresByScoreId(List scoreIds) {
        Score.findAllByScoreIdInList(scoreIds)
    }

    def runActivityReport(String searchTerm, List filters, Map reportConfig, boolean approvedActivitiesOnly) {
        AggregatorIf aggregator = new AggregatorFactory().createAggregator(reportConfig)

        Map metadata = [distinctActivities:new HashSet() , distinctSites:new HashSet(), distinctProjects:new HashSet(), activitiesByType:[:]]

        Closure aggregateActivityWithMetadata =  { AggregatorIf aggregatorIf, Map activity ->
            aggregateActivity(aggregatorIf, activity)
            updateMetadata(activity, metadata)
        }
        queryPaginated(filters, searchTerm, approvedActivitiesOnly, aggregator, aggregateActivityWithMetadata)

        GroupedAggregationResult allResults = aggregator.result()

        [results:allResults, metadata:[activities: metadata.distinctActivities.size(), sites:metadata.distinctSites.size(), projects:metadata.distinctProjects, activitiesByType:metadata.activitiesByType]]
    }

    def runReport(String searchTerm, List filters, Map reportConfig, String index = HOMEPAGE_INDEX) {
        AggregatorIf aggregator = new AggregatorFactory().createAggregator(reportConfig)

        Map metadata = [distinctProjects:new HashSet()]

        Closure aggregateProjects =  { Map project ->
            metadata.distinctProjects.add(project.projectId)
            aggregator.aggregate(project)
        }
        queryPaginatedWithScrollApi(filters, searchTerm, aggregateProjects, index)

        AggregationResult allResults = aggregator.result()

        [results:allResults, metadata:metadata]

    }

    private void queryPaginated(List filters, String searchTerm, Closure action, String index = HOMEPAGE_INDEX, List projectPropertiesToInclude = []) {
        Map params = [offset:0, max:20, fq:filters]
        if (projectPropertiesToInclude) {
            params.include = projectPropertiesToInclude
        }

        SearchResponse results = elasticSearchService.search(searchTerm, params, index)
        def total = results.hits.totalHits.value
        while (params.offset < total) {

            results.hits.hits.each { hit ->
                Map result = hit.sourceAsMap
                action(result)
            }
            params.offset += params.max

            results  = elasticSearchService.search(searchTerm, params, index)
        }
    }

    private void queryPaginatedWithScrollApi(List filters, String searchTerm, Closure action, String index = HOMEPAGE_INDEX) {
        Map params = [offset:0, max:20, fq:filters]

        SearchResponse results = elasticSearchService.search(searchTerm, params, index, [:], true)
        while (results.getHits().getHits().length != 0) {
            for (SearchHit hit : results.getHits().getHits()) {
                Map result = hit.sourceAsMap
                action(result)
            }

            results = elasticSearchService.client.scroll(new SearchScrollRequest(results.getScrollId()).scroll(new TimeValue(60000)), RequestOptions.DEFAULT)
        }

    }

    private void queryPaginated(List filters, String searchTerm, boolean approvedActivitiesOnly, AggregatorIf aggregator, Closure action, List projectPropertiesToInclude = null) {

        Closure aggregateActivityData = { Map project ->
            List activities = project.activities
            if (approvedActivitiesOnly) {
                activities = activities?.findAll{it.publicationStatus == PublicationStatus.PUBLISHED}
            }
            if (activities) {
                List activityIds = activities?.findAll{!it.externalIds}?.collect{it.activityId}
                Output.withNewSession {
                    List outputs = Output.findAllByActivityIdInListAndStatusNotEqual(activityIds, Status.DELETED)
                    Map<String, List> outputsByActivityId = outputs.groupBy { it.activityId }
                    activities?.each { activity ->
                        activity.outputs = outputsByActivityId[activity.activityId] ?: []
                        action(aggregator, activity)
                    }
                }
            }
        }

        queryPaginated(filters, searchTerm, aggregateActivityData, HOMEPAGE_INDEX, projectPropertiesToInclude)
    }

    def aggregate(List filters, String searchTerm) {
        List<Score> scores = Score.findAll()
        aggregate(filters, searchTerm, scores)
    }

    def aggregate(List filters) {
        aggregate(filters, null)
    }

    def aggregate(List filters, String searchTerm, List<Score> toAggregate, topLevelGrouping = null, boolean approvedActivitiesOnly = true, List projectPropertiesToInclude = null) {

        AggregationConfig topLevelConfig = aggregationConfigFromScores(toAggregate, topLevelGrouping)

        AggregatorIf aggregator = new AggregatorFactory().createAggregator(topLevelConfig)

        Map metadata = [distinctActivities:new HashSet() , distinctSites:new HashSet(), distinctProjects:new HashSet(), activitiesByType:[:]]

        Closure aggregateActivityWithMetadata =  { AggregatorIf aggregatorIf, Map activity ->
            aggregateActivity(aggregatorIf, activity)
            updateMetadata(activity, metadata)
        }
        queryPaginated(filters, searchTerm, approvedActivitiesOnly, aggregator, aggregateActivityWithMetadata, projectPropertiesToInclude)

        GroupedAggregationResult allResults = aggregator.result()
        def outputData = allResults
        if (topLevelGrouping == null ) {
            outputData = postProcessOutputData(allResults.groups? allResults.groups[0].results : [], toAggregate)
        }

        [outputData:outputData, metadata:[activities: metadata.distinctActivities.size(), sites:metadata.distinctSites.size(), projects:metadata.distinctProjects, activitiesByType:metadata.activitiesByType]]
    }

    private List postProcessOutputData(List outputData, List scores) {
        List processedOutputData = []
        outputData.each { result ->
            Score score = scores.find{it.label == result.label}

            if (!score) {
                println "No score for ${result.label}"
                return
            }

            Map resultMap = [scoreId:score.scoreId, label:score.label, description:score.description, displayType:score.displayType, outputType: score.outputType, isOutputTarget: score.isOutputTarget, category: score.category, result: result.properties]
            processedOutputData << resultMap
        }
        processedOutputData
    }

    private AggregationConfig aggregationConfigFromScores(List<Score> scores = null, Map topLevelGrouping = null) {
        if (!scores) {
            scores = Score.findAll()
        }

        List config = scores.collect{
            it.configuration.label = it.label
            it.configuration
        }
        GroupingConfig topLevelGroupingConfig = new GroupingConfig(topLevelGrouping?:[:])

        AggregationConfig aggregationConfig
        if (topLevelGrouping?.filterValue) {
            aggregationConfig = new FilteredAggregationConfig(childAggregations: config, filter:topLevelGroupingConfig)
        }
        else {
            aggregationConfig = new GroupingAggregationConfig(childAggregations: config, groups:topLevelGroupingConfig)
        }
        aggregationConfig
    }

    private def aggregateActivity (AggregatorIf aggregator, Map activity) {

        activity.outputs.each { output ->
            Map outputData = outputService.toMap(output)
            outputData.activity = activity
            aggregator.aggregate(outputData)
        }
    }

    private def updateMetadata(Map activity, Map metadata) {

        metadata.distinctActivities << activity.activityId
        if (!metadata.activitiesByType[activity.type]) {
            metadata.activitiesByType[activity.type] = 0
        }
        metadata.activitiesByType[activity.type] = metadata.activitiesByType[activity.type] + 1

        metadata.distinctProjects << activity?.projectId
        if (activity?.sites) {
            metadata.distinctSites << activity.sites.siteId
        }
    }

    /**
     * Returns aggregated scores for a specified project.
     * @param projectId the project of interest.
     * @param aggregationSpec defines the scores to be aggregated and if any grouping needs to occur.
     * [{score:{name: , units:, aggregationType}, groupBy: {entity: <one of 'activity', 'output', 'project', 'site>, property: String <the entity property to group by>}, ...]
     *
     * @return the results of the aggregation.  The results will be a List of Maps, the structure of each Map is
     * described in @see au.org.ala.ecodata.reporting.Aggregation.results()
     *
     */
    List projectSummary(String projectId, List aggregationSpec, boolean approvedActivitiesOnly = false, Map topLevelAggregationConfig = null) {

        // We definitely could be smarter about this query - only getting activities with outputs of particular
        // types or containing particular scores for example.
        List activities = activityService.findAllForProjectId(projectId, 'FLAT')
        aggregate(activities, aggregationSpec, approvedActivitiesOnly, topLevelAggregationConfig)
    }

    List aggregate(List activities, List aggregationSpec, boolean approvedActivitiesOnly = false, Map topLevelAggregationConfig = null) {
        aggregateActivities(activities, aggregationSpec, approvedActivitiesOnly, topLevelAggregationConfig)
    }

    List aggregateActivities(List activities, List aggregationSpec, boolean approvedActivitiesOnly = false, Map topLevelAggregationConfig = null) {
        if (approvedActivitiesOnly) {
            activities = activities.findAll{it.publicationStatus == PublicationStatus.PUBLISHED}
        }

        AggregationConfig aggregationConfig = aggregationConfigFromScores(aggregationSpec, topLevelAggregationConfig)
        AggregatorIf aggregator = new AggregatorFactory().createAggregator(aggregationConfig)

        activities.each { activity ->
            aggregateActivity(aggregator, activity)
        }

        GroupedAggregationResult allResults = aggregator.result()

        allResults.groups.each { group ->
            group?.results = postProcessOutputData(group?.results?:[], aggregationSpec)
        }
        return topLevelAggregationConfig ? allResults.groups : allResults.groups[0]?.results
    }

    def outputTargetReport(List filters, String searchTerm = null) {
        def scores = Score.findAllByIsOutputTarget(true)

        outputTargetReport(filters, searchTerm, scores)
    }

    def outputTargetReport(List filters, String searchTerm, scores, boolean approvedActivitiesOnly = true) {

        def groupingSpec = [property:'activity.programSubProgram', type:'discrete']
        List projectPropertiesToInclude = ['projectId', 'activities']

        aggregate(filters, searchTerm, scores, groupingSpec, approvedActivitiesOnly, projectPropertiesToInclude)
    }

    def outputTargetsBySubProgram(params) {
        outputTargetsBySubProgram(params, null)
    }

    def outputTargetsBySubProgram(params, scores) {

        params += [offset:0, max:200]
        def targetsBySubProgram = [:]
        def queryString = params.query ?: "*:*"
        List include = ["associatedProgram", "associatedSubProgram", "outputTargets"]
        params.include = include
        SearchResponse results = elasticSearchService.search(queryString, params, "homepage")

        def propertyAccessor = new PropertyAccessor("target")
        long total = results.hits.totalHits.value
        while (params.offset < total) {

            SearchHit[] hits = results.hits.hits
            for (SearchHit hit : hits) {
                Map project = hit.sourceAsMap
                project.outputTargets?.each { target ->
                    def program = project.associatedProgram + ' - ' + project.associatedSubProgram
                    if (!targetsBySubProgram[program]) {
                        targetsBySubProgram[program] = [:]
                    }
                    if ((target.scoreId || target.scoreLabel) && target.target) {
                        if (!scores || scores.find {(it.scoreId == target.scoreId) || (it.label == target.scoreLabel)}) {
                            def value = propertyAccessor.getPropertyAsNumeric(target)
                            if (value == null) {
                                log.warn project.projectId + ' ' + target.scoreLabel + ' ' + target.target + ':' + value
                            } else {
                                String label = target.scoreLabel
                                if (!label && scores) {
                                    def score = scores.find({it.scoreId == target.scoreId})
                                    label = score.label
                                }
                                if (!targetsBySubProgram[program][label]) {
                                    targetsBySubProgram[program][label] = [scoreId: target.scoreId, count: 0, total: 0]
                                }
                                targetsBySubProgram[program][label].total += value
                                targetsBySubProgram[program][label].count++

                            }
                        }
                    }
                }
            }
            params.offset += params.max

            results  = elasticSearchService.search("*:*", params, "homepage")
        }
        targetsBySubProgram
    }

    /**
     * Produces a list of users with permissions for the supplied hub
     */
    def userSummary(String hubId, PrintWriter writer) {

        // Find all users with a recorded login to MERIT
        // Find all ACL entries matching those users.
        int batchSize = 100
        writeUserSummaryHeader(writer)
        Map batchOptions =  [max:batchSize, offset:0, sort:'userId', order:'asc']
        List users = User.findAllByLoginHub(hubId,batchOptions)
        while (users) {
            Map<String, Map> permissionsByUser = UserPermission.findAllByUserIdInList(users.collect{it.userId}).groupBy{it.userId}
            Map<String, au.org.ala.web.UserDetails> userDetails = lookupUserDetails(users.collect{it.userId})
            Map<String, Map> userSummary = [:]
            permissionsByUser.each { String userId, List<UserPermission> permissions ->
                User user = users.find{it.userId == userId}
                Map permissionsForHub = processUser(hubId, user, permissions)
                if (userDetails[userId]) {
                    userSummary[userId] = [email:userDetails[userId].email, displayName:userDetails[userId].displayName] + permissionsForHub
                }
                else {
                    userSummary[userId] = permissionsForHub
                }
            }

            writeUsers(userSummary, writer)

            batchOptions.offset += batchSize
            log.info("Processed "+batchOptions.offset+" users for the user summary report")
            users = User.findAllByLoginHub(hubId, batchOptions)
        }

    }


    private Map<String, au.org.ala.web.UserDetails> lookupUserDetails(List<String> userIds) {
        def userList = authService.getUserDetailsById(userIds)
        userList?.users
    }

    private Map processUser(String hubId, User user, List<UserPermission> permissions) {
        Hub hub = Hub.findByHubId(hubId)
        Map userSummary = [userId: user.userId, lastLoginTime:user.getUserHub(hubId).lastLoginTime, hub:hub]
        List hubPermissions = permissions.findAll{it.entityType == Hub.class.name}
        userSummary.hubPermissions = hubPermissions.collect{it.accessLevel.name()}

        List projectIds = permissions.findAll{it.entityType == Project.class.name}.collect{it.entityId}
        List muIds = permissions.findAll{it.entityType == ManagementUnit.class.name}.collect{it.entityId}
        List programIds = permissions.findAll{it.entityType == Program.class.name}.collect{it.entityId}
        List orgIds = permissions.findAll{it.entityType == Organisation.class.name}.collect{it.entityId}

        // TODO not sure what to do about organisations at this time.
        List<Project> projects = Project.findAllByHubIdAndProjectIdInList(hubId, projectIds)
        List<ManagementUnit> mus = ManagementUnit.findAllByHubIdAndManagementUnitIdInList(hubId, muIds)
        List<Program> programs = Program.findAllByHubIdAndProgramIdInList(hubId, programIds)
        List<Organisation> organisations = Organisation.findAllByHubIdAndOrganisationIdInList(hubId, orgIds)

        userSummary.projects = projects.collect { Project project ->
            Program subProgram = Program.findByProgramId(project.programId)
            Program program = subProgram?.parent

            if (!program) {
                program = subProgram
                subProgram = null
            }
            AccessLevel level = permissions.find{it.entityId == project.projectId}.accessLevel
            [projectId: project.projectId, grantId: project.grantId, externalId: project.externalId, name: project.name, associatedProgram: program?.name ?: "", associatedSubProgram: subProgram?.name ?: "", access: level.name()]
        }
        userSummary.managementUnits = mus.collect { ManagementUnit mu ->
            AccessLevel level = permissions.find{it.entityId == mu.managementUnitId}.accessLevel
            [managementUnitId: mu.managementUnitId, name: mu.name, access: level.name()]
        }
        userSummary.programs = programs.collect { Program program ->
            AccessLevel level = permissions.find{it.entityId == program.programId}.accessLevel
            [programId: program.programId, name: program.name, access: level.name()]
        }
        userSummary.organisations = organisations.collect { Organisation organisation ->
            AccessLevel level = permissions.find{it.entityId == organisation.organisationId}.accessLevel
            [organisationId: organisation.organisationId, name: organisation.name, access: level.name()]
        }
        userSummary
    }

    private void writeUserSummaryHeader(PrintWriter writer) {
        writer.println("User Id, Name, Email, Last Login, Role, Type, ID, Grant ID, External ID, Name, Program, Sub Program, Access Role")
    }

    private void writeUsers(Map<String, Map> userSummary, PrintWriter writer, boolean repeatUserInformation = true) {
        userSummary.values().each { user->
            boolean firstRow = true
            boolean printUserDetails = repeatUserInformation || firstRow
            String hubPath = user.hub.urlPath
            List translatedHubPermissions = user.hubPermissions?.collect { String accessLevel ->
                messageSource.getMessage('accessLevel.hub.'+hubPath+'.'+accessLevel, null, accessLevel, Locale.getDefault())
            }
            String role = translatedHubPermissions?.join(',')?:'none'
            String userDetails = user.userId+","+user.displayName+","+user.email+","+user.lastLoginTime+","+role+','
            String blanks = ",,,,,"

            user.projects?.each { project ->
                writer.print(printUserDetails?userDetails:blanks)
                String translatedRole = messageSource.getMessage('accessLevel.project.'+hubPath+'.'+project.access, null, project.access, Locale.getDefault())
                writer.println("Project,"+project.projectId+","+project.grantId+","+project.externalId+",\""+project.name+"\","+project.associatedProgram+","+project.associatedSubProgram+','+translatedRole)
                firstRow = false
            }
            user.managementUnits?.each {
                writer.print(printUserDetails?userDetails:blanks)
                String translatedRole = messageSource.getMessage('accessLevel.managementUnit.'+hubPath+'.'+it.access, null, it.access, Locale.getDefault())
                writer.println("Management Unit,"+it.managementUnitId+",,,\""+it.name+"\",,,"+translatedRole)
                firstRow = false
            }
            user.programs?.each {
                writer.print(printUserDetails?userDetails:blanks)
                String translatedRole = messageSource.getMessage('accessLevel.program.'+hubPath+'.'+it.access, null, it.access, Locale.getDefault())
                writer.println("Program,"+it.programId+",,,\""+it.name+"\",,,"+translatedRole)
                firstRow = false
            }
            user.organisations?.each {
                writer.print(printUserDetails?userDetails:blanks)
                String translatedRole = messageSource.getMessage('accessLevel.organisation.'+hubPath+'.'+it.access, null, it.access, Locale.getDefault())
                writer.println("Organisation,"+it.organisationId+",,,\""+it.name+"\",,,"+translatedRole)
                firstRow = false
            }
        }
    }

    def exportShapeFile(projectIds, name, outputStream, List siteIds = null) {

        ShapefileBuilder builder = new ShapefileBuilder(projectService, siteService)
        builder.setName(name)
        projectIds.each { projectId ->
            builder.addProject(projectId, siteIds)
        }
        builder.writeShapefile(outputStream)
    }

    /**
     *
     * @param id management unit Id
     * @return
     */
    List getReportsOfManagementUnit(String id){
        List<Report> reports = Report.findAllByManagementUnitIdAndStatusNotEqual(id,Status.DELETED)
        List<Map> activities = activityService.getAll(reports.activityId,['all'])

        List hasReports = activities.findAll{
            it.outputs?.size()>0
        }
        hasReports.each{
            def report = reports.find {it.activityId == it.activityId}
            if (report){
                it['reportId'] = report['reportId']
                it['reportName'] = report['name']
                it['reportDesc'] = report['description']
            }
        }
        return hasReports
    }

    /**
     *
     * @param muIds a list of management unit Ids
     * @return
     */
    Date[] getPeriodOfManagmentUnitReport(String[] muIds ){
        List<String> activityIds = Report.findAllByManagementUnitIdInList(muIds.toList()).activityId
        Date[] period = activityService.getPeriod(activityIds)
    }

    /**
     * Generate report for entity
     * @param startDate
     * @param endDate
     * @param reportDownloadBaseUrl  Base url of downloading generated report
     * @param senderEmail
     * @param systemEmail
     * @param receiverEmail
     * @param entity managementUnit or organisation
     * @param hubId
     * @return
     */
    Map generateReportsInPeriods(String startDate, String endDate, String reportDownloadBaseUrl, String senderEmail, String systemEmail, String receiverEmail, boolean isSummary, String entity, String hubId ){
        List<Map> reports
        switch (entity) {
            case ORG:
                reports =  organisationService.getReportingActivities(startDate, endDate, hubId)
                break
            case MU:
            default:
                reports =  managementUnitService.getReportingActivities(startDate, endDate)
                break
        }

        int countOfReports = reports ? reports.sum{it.activities?.count{it.progress!=Activity.PLANNED}} : 0

        Map params = [:]
        params.fileExtension = "xlsx"
        params.reportDownloadBaseUrl = reportDownloadBaseUrl
        params.senderEmail = senderEmail
        params.systemEmail = systemEmail
        params.email = receiverEmail

        Closure doDownload = { File file ->
            XlsExporter exporter = new XlsExporter(file.absolutePath)
            switch (entity) {
                case ORG:
                    OrganisationXlsExporter orgXlsExporter = new OrganisationXlsExporter(exporter, [], [:])
                    orgXlsExporter.export(reports, isSummary)
                    break
                case MU:
                default:
                    ManagementUnitXlsExporter muXlsExporter = new ManagementUnitXlsExporter(exporter)
                    muXlsExporter.export(reports, isSummary)
                    break
            }
            exporter.sizeColumns()
            exporter.save()
        }
        String downloadId = downloadService.generateReports(params, doDownload)
        Map message =[:]
        if (countOfReports>0){
            message = [message:"Your will receive an email notification when report is generated", details:downloadId]
        }else{
            message = [message:"Your download will be emailed to you when it is complete. <p> WARNING, the period you requested may not have reports.", details: downloadId]
        }
        return message
    }

    /**
     * Returns aggregated scores for a specified project.
     * @param organisation the organisation of interest.
     * @param aggregationSpec defines the scores to be aggregated and if any grouping needs to occur.
     * [{score:{name: , units:, aggregationType}, groupBy: {entity: <one of 'activity', 'output', 'organisation', 'site>, property: String <the entity property to group by>}, ...]
     *
     * @return the results of the aggregation.  The results will be a List of Maps, the structure of each Map is
     * described in @see au.org.ala.ecodata.reporting.Aggregation.results()
     *
     */
    List organisationSummary(Organisation organisation, List aggregationSpec, boolean approvedActivitiesOnly = false, Map topLevelAggregationConfig = null) {

        List activities = activityService.findAllForOrganisationId(organisation.organisationId, 'FLAT')
        // Make the organisation available to the aggregation as one of the Scores
        // needs access to it.
        List aggregationData = activities.collect{it+[organisation:organisation]}
        aggregate(aggregationData, aggregationSpec, approvedActivitiesOnly, topLevelAggregationConfig)
    }
}
