package au.org.ala.ecodata.metadata

import org.apache.poi.ss.usermodel.Sheet
import spock.lang.Specification

class OutputUploadTemplateBuilderSpec extends Specification {

    def "data follows emitted headers when image and geoMap fields are omitted"() {
        given:
        def model = [
                [name: 'photo', label: 'Photo', dataType: 'image'],
                [name: 'notes', label: 'Notes', dataType: 'text'],
                [name: 'location', label: 'Location', dataType: 'geoMap'],
                [name: 'species', label: 'Species', dataType: 'species'],
                [name: 'choices', label: 'Choices', dataType: 'stringList']
        ]
        def data = [[photo: [url: 'photo.jpg'], notes: 'observed', location: 'site',
                     species: [scientificName: 'Acacia'], choices: ['a', 'b', 'c', 'd']]]
        def builder = new OutputUploadTemplateBuilder('test', 'test', model, data, false, true, true, false)

        when:
        builder.build()
        Sheet sheet = builder.workbook.getSheet('test')

        then:
        sheet.getRow(0).collect { it.toString() } == ['notes', 'species', 'choices', 'choices', 'choices', 'choices']
        sheet.getRow(2).collect { it.toString() } == ['observed', 'Acacia', 'a', 'b', 'c', 'd']
        sheet.getRow(2).lastCellNum == sheet.getRow(0).lastCellNum

        cleanup:
        builder.cleanup()
    }

    def "expanded columns and serial numbers use their corresponding values"() {
        given:
        def model = [
                [name: 'photo', label: 'Photo', dataType: 'image'],
                [name: 'species', label: 'Species', dataType: 'species'],
                [name: 'location', label: 'Location', dataType: 'geoMap'],
                [name: 'notes', label: 'Notes', dataType: 'text', path: 'records']
        ]
        def fields = [
                image: [fields: [[name: 'url', label: 'URL', dataType: 'text'], [name: 'licence', label: 'Licence', dataType: 'text']]],
                species: [fields: [[name: 'scientificName', label: 'Scientific name', dataType: 'text']]],
                geoMap: [fields: [[name: '', label: 'Site', dataType: 'text'], [name: 'Latitude', label: 'Latitude', dataType: 'number']]]
        ]
        def data = [[serial: 7, photo: [url: 'photo.jpg', licence: 'CC BY'], species: [scientificName: 'Acacia'],
                     location: 'site', locationLatitude: -35, notes: 'observed']]
        def builder = new OutputUploadTemplateBuilder('test', 'test', model, data, false, true, true, true, [:], fields)

        when:
        builder.build()
        Sheet sheet = builder.workbook.getSheet('test')

        then:
        sheet.getRow(0).collect { it.toString() } == ['serial', 'photo.url', 'photo.licence', 'species.scientificName', 'location', 'locationLatitude', 'records.notes']
        sheet.getRow(2).collect { it.toString() } == ['7.0', 'photo.jpg', 'CC BY', 'Acacia', 'site', '-35.0', 'observed']
        sheet.getRow(2).lastCellNum == sheet.getRow(0).lastCellNum

        cleanup:
        builder.cleanup()
    }
}
