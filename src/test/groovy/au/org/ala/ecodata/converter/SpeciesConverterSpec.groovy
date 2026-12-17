package au.org.ala.ecodata.converter

import spock.lang.Specification

class SpeciesConverterSpec extends Specification {
    def "isRecordValid returns correct results for various input combinations"(Map record, boolean expected) {
        expect:
        SpeciesConverter.isRecordValid(record) == expected

        where:
        record                                                              | expected
        [scientificName: null, vernacularName: null]                        | false
        [scientificName: "", vernacularName: ""]                            | false
        [scientificName: "Acacia dealbata", vernacularName: null]           | true
        [scientificName: "", vernacularName: "Silver Wattle"]               | true
        [scientificName: "Eucalyptus globulus", vernacularName: "Blue Gum"]|| true
        [vernacularName: "Koala Tree"]                                      | true
        [:]                                                                 | false
        [scientificName: "Banksia", vernacularName: "", extraField: 123]    | true
        null                                                                | false
    }

    def "converter should sanitize scientificName and vernacularName"() {
        setup:
        Map data = [species: [scientificName: "<b>Acacia </b>dealbata", commonName: "<i>Silver Wattl</i>e", outputSpeciesId: "123"]]
        Map metadata = [name: "species"]

        when:
        List<Map> result = new SpeciesConverter().convert(data, metadata)

        then:
        result.size() == 1
        result[0].scientificName == "Acacia dealbata"
        result[0].vernacularName == "Silver Wattle"
    }

    def "converter should evaluate expression in species record context and not mutate caller context"() {
        setup:
        Map data = [species: [scientificName: "Acacia dealbata", outputSpeciesId: "123"], agentAbundance: 10]
        Map metadata = [
                name: "species",
                dwcAttribute: "individualCount",
                returnType: "java.lang.Integer",
                dwcExpression: "['context']['record']['scientificName'] == 'Acacia dealbata' ? ['agentAbundance'] : 0"
        ]
        Map context = [record: [scientificName: "Should not change"]]

        when:
        List<Map> result = new SpeciesConverter().convert(data, metadata, context)

        then:
        result.size() == 1
        result[0].individualCount == 10
        context.record.scientificName == "Should not change"
    }

    def "converter should skip expression assignment when attribute or expression is missing"() {
        setup:
        Map data = [species: [scientificName: "Acacia dealbata", outputSpeciesId: "123"], agentAbundance: 10]
        List<Map> missingAttribute = new SpeciesConverter().convert(data, [name: "species", dwcExpression: "['agentAbundance']"])

        when:
        List<Map> missingExpression = new SpeciesConverter().convert(data, [name: "species", dwcAttribute: "individualCount"])

        then:
        missingAttribute.size() == 1
        !missingAttribute[0].containsKey("individualCount")
        missingExpression.size() == 1
        !missingExpression[0].containsKey("individualCount")
    }

    def "converter should not assign dwcAttribute when expression result is null"() {
        setup:
        Map data = [species: [scientificName: "Acacia dealbata", outputSpeciesId: "123"]]
        Map metadata = [name: "species", dwcAttribute: "individualCount", dwcExpression: "null"]

        when:
        List<Map> result = new SpeciesConverter().convert(data, metadata)

        then:
        result.size() == 1
        !result[0].containsKey("individualCount")
    }

    def "converter should assign dwcDefault when expression evaluation fails"() {
        setup:
        Map data = [species: [scientificName: "Acacia dealbata", outputSpeciesId: "123"]]
        Map metadata = [
                name: "species",
                dwcAttribute: "individualCount",
                returnType: "java.lang.Integer",
                dwcDefault: 7,
                dwcExpression: "T(java.lang.Integer).parseInt('notANumber')"
        ]

        when:
        List<Map> result = new SpeciesConverter().convert(data, metadata)

        then:
        result.size() == 1
        result[0].individualCount == 7
    }

    def "converter should assign expression text when evaluation fails and dwcDefault is null"() {
        setup:
        Map data = [species: [scientificName: "Acacia dealbata", outputSpeciesId: "123"]]
        String expression = "T(java.lang.Integer).parseInt('notANumber')"
        Map metadata = [
                name: "species",
                dwcAttribute: "individualCount",
                returnType: "java.lang.Integer",
                dwcExpression: expression
        ]

        when:
        List<Map> result = new SpeciesConverter().convert(data, metadata)

        then:
        result.size() == 1
        result[0].individualCount == expression
    }

    def "converter should evaluate additional dwcExpressions and merge results into species record"() {
        setup:
        Map data = [
                species : [scientificName: "Acacia dealbata", commonName: "Silver Wattle", outputSpeciesId: "123"],
                juvenile: 2,
                adult   : 3
        ]
        Map metadata = [
                name         : "species",
                dwcAttribute : "individualCount",
                returnType   : "java.lang.Integer",
                dwcExpression: "['juvenile'] + ['adult']",
                dwcExpressions: [
                        [dwcAttribute: "occurrenceRemarks", dwcExpression: "['context']['record']['name'] + ' observed'"],
                        [dwcAttribute: "organismQuantity", returnType: "java.lang.Integer", dwcExpression: "['juvenile']"]
                ]
        ]

        when:
        List<Map> result = new SpeciesConverter().convert(data, metadata)

        then:
        result.size() == 1
        result[0].individualCount == 5
        result[0].occurrenceRemarks == "Acacia dealbata observed"
        result[0].organismQuantity == 2
    }

    def "converter should process dwcExpressions in order and skip null expression results"() {
        setup:
        Map data = [species: [scientificName: "Acacia dealbata", outputSpeciesId: "123"]]
        Map metadata = [
                name          : "species",
                dwcExpressions: [
                        [dwcAttribute: "individualCount", returnType: "java.lang.Integer", dwcExpression: "1"],
                        [dwcAttribute: "individualCount", returnType: "java.lang.Integer", dwcExpression: "2"],
                        [dwcAttribute: "occurrenceStatus", dwcExpression: "null"]
                ]
        ]

        when:
        List<Map> result = new SpeciesConverter().convert(data, metadata)

        then:
        result.size() == 1
        result[0].individualCount == 2
        !result[0].containsKey("occurrenceStatus")
    }

}
