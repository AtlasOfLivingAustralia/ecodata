package au.org.ala.ecodata.converter

class SpeciesConverter implements RecordFieldConverter {
    List<String> REPLACE_PATTERN = [
            "(Unmatched taxon)",
            "<[^>]*>"
    ]

    List<Map> convert(Map data, Map metadata = [:], Map context = [:]) {
        if ((data == null) || (data[metadata.name] == null) ) {
           return []
        }

        Map record = [:]
        // if species data not found, return a list of empty map
        if(data[metadata.name] == null){
            return [record]
        }

        record.scientificNameID = record.guid = data[metadata.name]?.guid
        record.scientificName = cleanName(getScientificName(data, metadata))
        record.vernacularName = cleanName(data[metadata.name]?.commonName)
        record.name = cleanName(record.scientificName ?: record.vernacularName)

        // Force outputSpeciesId generation if not coming in the original data
        if(data[metadata.name] && !data[metadata.name]?.outputSpeciesId) {
            data[metadata.name].outputSpeciesId = UUID.randomUUID().toString()
        }

        record.occurrenceID = record.outputSpeciesId = data[metadata.name]?.outputSpeciesId

        String attributeName = metadata[DWC_ATTRIBUTE_NAME]
        String expression = metadata[DWC_EXPRESSION]
        if (attributeName && expression) {
            Map contextCopy = new HashMap(context)
            contextCopy.record = record
            def result = evaluateExpression(expression, data, metadata[DWC_DEFAULT], metadata, contextCopy)
            if (result != null)
                record[attributeName] = result
        }

        [record]
    }

    /**
     * Get scientific name based on following conditions
     * 1. get value of scientificName property
     * 2. get value of name property
     * @param data
     * @param metadata
     * @return
     */
    String getScientificName(Map data, Map metadata) {
        data[metadata.name]?.scientificName ?: data[metadata.name]?.name
    }

    String cleanName (String name) {
        REPLACE_PATTERN.each {
            name = name?.replaceAll(it, "")
        }

        name?.trim()
    }

    static boolean isRecordValid (Map record) {
        if (!record)
            return false

        List invalid = [null, ""]
        [record.scientificName, record.vernacularName].any { it !in invalid }
    }
}
