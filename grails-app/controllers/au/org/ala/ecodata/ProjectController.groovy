package au.org.ala.ecodata


import au.org.ala.ecodata.reporting.ProjectXlsExporter
import au.org.ala.ecodata.reporting.XlsExporter
import grails.converters.JSON
import grails.gorm.transactions.Transactional
import org.apache.http.HttpStatus

import static au.org.ala.ecodata.ElasticIndex.HOMEPAGE_INDEX

@Transactional
@au.ala.org.ws.security.RequireApiKey(scopesFromProperty=["app.readScope"])
class ProjectController {

    static responseFormats = ['json', 'xml', 'xslx', 'shp']
    static allowedMethods = [scoreDataForActivity: "POST"]

    def projectService, siteService, commonService, reportService, metadataService, reportingService, activityService, userService
    ElasticSearchService elasticSearchService
    ManagementUnitService managementUnitService
    OrganisationService organisationService
    ProgramService programService
    ParatooService paratooService

    static final BRIEF = 'brief'
    static final RICH = 'rich'

    // JSON response is returned as the unconverted model with the appropriate
    // content-type. The JSON conversion is handled in the filter. This allows
    // for universal JSONP support.
    def asJson = { model ->
        response.setContentType("application/json;charset=UTF-8")
        render model as JSON
    }

	static ignore = ['action','controller','id']

    def index() {
        render "${Project.count()} sites"
    }

    def list() {
        println 'brief = ' + params.brief
        def list = projectService.list(params.brief, params.includeDeleted, params.citizenScienceOnly)
        list.sort {it.name}
        render list as JSON
    }
	
	def promoted() {
        def list = projectService.promoted()
        list.sort {it.name}
        render list as JSON
	}
	
    def get(String id) {
        def citizenScienceOnly = params.boolean('citizenScienceOnly', false)
        def includeDeleted = params.boolean('includeDeleted', false)
        def levelOfDetail = []
        if (params.brief || params.view == BRIEF) { levelOfDetail << BRIEF }
        if (params.view == RICH) { levelOfDetail << RICH }
        if (params.view == ProjectService.ALL) { levelOfDetail = ProjectService.ALL }
        if (params.view == ProjectService.OUTPUT_SUMMARY) {levelOfDetail = ProjectService.OUTPUT_SUMMARY}
        if (params.view == ProjectService.PRIVATE_SITES_REMOVED) {levelOfDetail << ProjectService.PRIVATE_SITES_REMOVED}
        if (!id) {
            def list = projectService.list(levelOfDetail, includeDeleted, citizenScienceOnly)
            list.sort {it.name}
            asJson([list: list])
        } else {
            def p = params?.version ?
                    AuditMessage.findAllByProjectIdAndEntityTypeAndDateLessThanEquals(id, Project.class.name, new Date(params.version as Long), [sort:'date', order:'desc', max: 1])[0].entity :
                    Project.findByProjectId(id)

            if (p) {

                withFormat {
                    json {
                        asJson projectService.toMap(p, levelOfDetail, includeDeleted, params?.version)
                    }
                    xlsx {
                        asXlsx projectService.toMap(p, 'all', false, params?.version)  // Probably should only support one level of detail?
                    }
                    shp {
                        String siteIds = params.siteIds
                        asShapefile p, siteIds // Make sure sites are included
                    }
                    geojson {
                        String siteIds = params.siteIds
                        List siteIdList = (siteIds ?: null)?.split(',') as List
                        Map geojson = projectService.toGeoJSON([p.projectId], siteIdList)
                        response.setContentType("application/octet-stream")
                        response.setHeader("Content-disposition", "filename=projectSites.geojson")
                        response.outputStream << (geojson as JSON).toString()
                        response.outputStream.flush()
                    }
                }


            } else {
                render (status: 404, text: 'No such id')
            }
        }
    }
    /**
     * Returns a the List of services being delivered by this project with target information for each score.
     * @param projectId the projectId of the project
     * @return
     */

    def getProjectServicesWithTargets(String id){
        def result = projectService.getProjectServicesWithTargets(id)
        render result as JSON
    }

    def asXlsx(project) {

        XlsExporter exporter = new XlsExporter(URLEncoder.encode(project.name, 'UTF-8'))
        exporter.setResponseHeaders(response)
        ProjectXlsExporter projectExporter = new ProjectXlsExporter(projectService, exporter, managementUnitService, organisationService, programService, metadataService)
        projectExporter.export(project)
        exporter.sizeColumns()

        exporter.save(response.outputStream)
    }

    def asShapefile(project, String siteIds) {
        if (siteService.doesProjectHaveSite(project.projectId)) {
            def name = 'projectSites'
            response.setContentType("application/zip")
            response.setHeader("Content-disposition", "filename=${name}.zip")
            List siteIdList = (siteIds ?: null)?.split(',') as List
            reportService.exportShapeFile([project.projectId], name, response.outputStream, siteIdList)
            response.outputStream.flush()
        }
        else {
            render status: 404, text: 'No sites are configured for this project'
        }
    }

    @au.ala.org.ws.security.RequireApiKey(scopesFromProperty=["app.writeScope"])
    def delete(String id) {
        Project project = Project.findByProjectId(id)
        if (project) {
            boolean destroy = params.destroy == null ? false : params.destroy.toBoolean()
            Map result = projectService.delete(id, destroy)
            if (!result.error) {
                render (status: 200, text: 'deleted')
            }
            else {
                render (status:400, text:result.error)
            }

        } else {
            render (status: 404, text: 'No such id')
        }
    }

    def resurrect(String id) {
        def p = Project.findByProjectId(id)
        if (p) {
            p.status = 'active'
            p.save(flush: true)
            render (status: 200, text: 'raised from the dead')
        } else {
            render (status: 404, text: 'No such id')
        }
    }

    /**
     * @param id the project to delete sites from.
     * Optional JSON formatted POST body can include:
     * siteIds - a list of site ids containing the sites to remove.
     * deleteOrphans - if true, a site with no associated projects or activities will be deleted.
     *
     */
    @au.ala.org.ws.security.RequireApiKey(scopesFromProperty=["app.writeScope"])
    def deleteSites(String id){
        Map payload = request.JSON
        Map status = siteService.deleteSitesFromProject(id, payload.siteIds, payload.deleteOrphans?:false)
        if(status.status == 'ok'){
            asJson status
        } else {
            render (status: 500, text: 'No such id')
        }
    }

    /**
     * Update the site for project.
     * @param id
     * @return
     */
    @au.ala.org.ws.security.RequireApiKey(scopesFromProperty=["app.writeScope"])
    def updateSites(String id){
        log.debug("Updating the sites for projectID : " + id)
        def props = request.JSON
        log.debug "${props}"
        def allCurrentSites = []
        Site.findAllByProjects(id).each{
          allCurrentSites << it.siteId
        }
        //sites to remove...

        log.debug("Current sites: " + allCurrentSites)

        def doNothings = allCurrentSites.intersect(props.sites)

        def toAdd = props.sites.minus(doNothings)
        def toRemove = allCurrentSites.minus(doNothings)

        //sites to remove
        toAdd.each { siteId -> siteService.addProject(siteId, id) }
        toRemove.each { siteId -> siteService.removeProject(siteId, id) }
        def response = [status: 200]
        asJson response
    }

    /**
     * Create or update a project.
     *
     * @param id - identifies the resource
     * @return
     */
    @au.ala.org.ws.security.RequireApiKey(scopesFromProperty=["app.writeScope"])
    def update(String id) {
        def props = request.JSON
        log.debug "${props}"
        def result
        def message


        if (id) {
            result = projectService.update(props,id)
            message = [message: 'updated']
        } else {
            result = projectService.create(props)
            message = [message: 'created', projectId: result.projectId]
        }
        if (result.status == 'ok') {
            setResponseHeadersForProjectId(response, result.projectId)
            asJson(message)
        } else {
            log.error result.error.toString()
            if (result.errors) {
                respond result.errors
            }
            else {
                render status:400, text: result.error
            }

        }
    }

    def downloadProjectData() {

        def p = Project.findByProjectId(params.id)

        if (!p) {
            render (status: 404, text: 'No such id')
        } else {
            Set ids = new HashSet()
            ids << params.id;

            withFormat {
                json {
                    List projects = ids.collect{projectService.get(it,ProjectService.ALL)}
                    render projects as JSON
                }
                xlsx {
                    XlsExporter exporter = new XlsExporter("results")
                    exporter.setResponseHeaders(response)
                    ProjectXlsExporter projectExporter = new ProjectXlsExporter(projectService, exporter, managementUnitService, organisationService, programService, metadataService)

                    List projects = ids.collect{projectService.get(it,ProjectService.ALL)}
                    projectExporter.exportAllProjects(projects)
                    exporter.sizeColumns()

                    exporter.save(response.outputStream)
                }
            }
        }
    }

    def projectMetrics(String id) {

        def p = Project.findByProjectId(id)

        boolean approvedOnly = true
        boolean targetsOnly = false
        boolean includeTargets = true
        List scoreIds
        Map aggregationConfig = null

        Map paramData = request.JSON
        if (!paramData) {
            approvedOnly = params.getBoolean('approvedOnly')
            scoreIds = params.getList('scoreIds')
            targetsOnly = params.getBoolean('targetsOnly')
            includeTargets = params.getBoolean('includeTargets', true)
        }
        else {

            if (paramData.approvedOnly != null) {
                approvedOnly = paramData.approvedOnly
            }
            if (paramData.targetsOnly != null) {
                approvedOnly = paramData.targetsOnly
            }
            if (paramData.includeTargets != null) {
                includeTargets = paramData.includeTargets
            }
            scoreIds = paramData.scoreIds
            aggregationConfig = paramData.aggregationConfig
        }

        if (p) {
            render projectService.projectMetrics(id, targetsOnly, approvedOnly, scoreIds, aggregationConfig, includeTargets) as JSON

        } else {
            render (status: 404, text: 'No such id')
        }
    }

    /**
     * Request body should be JSON formatted of the form:
     * {
     *     "property1":value1,
     *     "property2":value2,
     *     etc
     * }
     * where valueN may be a primitive type or array.
     * The criteria are ANDed together.
     * If a property is supplied that isn't a property of the project, it will not cause
     * an error, but no results will be returned.  (this is an effect of mongo allowing
     * a dynamic schema)
     *
     * @return a list of the projects that match the supplied criteria
     */
    def search() {
        def searchCriteria = request.JSON

        def view = searchCriteria.remove('view') ?: ProjectService.BRIEF
        def projectList = projectService.search(searchCriteria, view)
        asJson projects:projectList
    }

    def findByAssociation(String entity, String id) {
        List projects = projectService.findAllByAssociation(entity+"Id", id, params.view ?: ProjectService.BRIEF) ?: []

        Map result = [count:projects.size(), projects:projects]
        render result as JSON
    }

    def findStateAndElectorateForProject() {
        if (!params.projectId) {
            render status:400, text: "projectId is a required parameter"
        } else {
            Map project = projectService.get(params.projectId)
            asJson projectService.findAndFormatStatesAndElectoratesForProject(project)
        }
    }

    def findByName() {
        if (!params.projectName) {
            render status:400, text: "projectName is a required parameter"
        } else {
            render projectService.findByName(params.projectName) as JSON
        }
    }

    /**
     * Deprecated since these APIs are not used by mobile apps.
     */
    @Deprecated
    @PreAuthorise
    def eSearch() {
        String error = ""
        if (params.max && !params.max.isNumber()) {
            error = "Invalid max parameter."
        } else if (params.offset && !params.offset.isNumber()) {
            error = "Invalid offset parameter."
        } else if (params.sort) {
            List options = ['nameSort', '_score', 'organisationSort']
            String found = options.find { it == params.sort }
            error = !found ? 'Invalid sort parameter (Accepted values: nameSort, _score, organisationSort ).' : ''
        } else if(params.order) {
            List options = ['ASC', 'DESC']
            String found = options.find { it == params.sort }
            error = !found ? 'Invalid order parameter (Accepted values: ASC, DESC ).' : ''
        }
        if (!error) {
            Map params = buildParams(params)
            def result = elasticSearchService.search(params.query, params, HOMEPAGE_INDEX)

            response.setContentType('application/json; charset="UTF-8"')
            render result
        } else {
            render status: 400, text: error
        }
    }

    def fetchDataSetRecords (String projectId, String dataSetId) {
        if (projectId && dataSetId) {
            List records = projectService.fetchDataSetRecords(projectId, dataSetId)
            render text: records as JSON, contentType: 'application/json'
        }
        else {
            render status: 400, text: "projectId and dataSetId are required parameters"
        }
    }

    def importProjectsFromSciStarter(){
        Map counts = projectService.importProjectsFromSciStarter()
        render(counts as JSON, contentType: 'application/json');
    }

    /**
     * get science types supported by CS projects
     * @return
     */
    def getScienceTypes(){
        List scienceTypes = grailsApplication.config.getProperty('biocollect.scienceType', List)
        render(text:  scienceTypes as JSON, contentType: 'application/json')
    }

    /**
     * get eco science types supported by ecoscience projects
     * @return
     */
    def getEcoScienceTypes(){
        List ecoScienceTypes = grailsApplication.config.getProperty('biocollect.ecoScienceType', List)
        render(text:  ecoScienceTypes as JSON, contentType: 'application/json')
    }

    /**
     * Get all UN regions
     * @return
     */
    def getUNRegions(){
        List regions = grailsApplication.config.getProperty('uNRegions', List)
        render( text: regions as JSON, contentType: 'application/json' )
    }

    /**
     * Get list of countries
     * @return
     */
    def getCountries(){
        List countries = grailsApplication.config.getProperty('countries', List)
        render( text: countries as JSON, contentType: 'application/json' )
    }


    /**
     * Get list of countries
     * @return
     */
    def getDataCollectionWhiteList(){
        List dataCollectionWhiteList = grailsApplication.config.getProperty('biocollect.dataCollectionWhiteList', List)
        render( text: dataCollectionWhiteList as JSON, contentType: 'application/json' )
    }

    def getDefaultFacets(){
        List facets = grailsApplication.config.getProperty('facets.project', List)
        render text: facets as JSON, contentType: 'application/json'
    }



    private Map buildParams(Map params){
        Map values = [:]
        values.sort = params.sort ?: 'nameSort'
        values.max = params.max ?: 10
        values.skipDefaultFilters = false
        values.offset = params?.offset ?: 0
        values.query = "docType:project AND (isCitizenScience:true)" + (params.query ? (" AND " + params.query) : "")
        values.order = params.order ?: 'ASC'

        values
    }

    private def setResponseHeadersForProjectId(response, projectId){
        response.addHeader("content-location", grailsApplication.config.getProperty('grails.serverURL') + "/project/" + projectId)
        response.addHeader("location", grailsApplication.config.getProperty('grails.serverURL') + "/project/" +  projectId)
        response.addHeader("entityId", projectId)
    }

    /**
     * @link ProjectService#scoreDataForActivityAndProject(String, String)
     */
    def scoreDataForActivityAndProject(String id) {
        def result = projectService.scoreDataForActivityAndProject(id)
        render result as JSON
    }

    /**
     * Given a list of ScoreIds, evaluates each score against the supplied activity data and returns the results.
     * This is used to evaluate scores for an activity before the activity is saved.
     * The payload must be JSON formatted of the form:
     * {
     *     "activityData": { ... },
     *     "scoreIds": [ ... ]
     * }
     */
    def scoreDataForActivity() {
        Map paramData = request.JSON
        Map activityData = paramData.activityData
        List scoreIds = paramData.scoreIds
        List<Score> scores = Score.findAllByScoreIdInList(scoreIds)
        def result = projectService.scoreDataForActivity(scores, activityData)
        render result as JSON
    }

    def meriPlanHistory(String id) {
        def project = Project.findByProjectId(id)
        if (!project) {
            render status: HttpStatus.SC_NOT_FOUND, text: 'No such id'
            return
        }
        List<Map> meriPlanHistory = projectService.getMeriPlanApprovalHistory(id)
        render meriPlanHistory as JSON
    }

}
