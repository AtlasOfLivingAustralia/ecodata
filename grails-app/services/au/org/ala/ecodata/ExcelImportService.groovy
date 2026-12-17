package au.org.ala.ecodata


import org.apache.poi.ss.usermodel.*
import org.apache.poi.ss.usermodel.DateUtil
import org.apache.poi.ss.util.CellReference

import java.text.SimpleDateFormat
/**
 * Converts a spreadsheet to a Map based on configuration.
 * Uses the same configuration as the grails excel-import-plugin.
 */
class ExcelImportService {

    /**
     * Takes a excel workbook and converts one sheet into a Map based on the supplied configuration.
     * @param workbook the excel workbook to import
     * @param config a Map of the form:
     * sheet:     <name of the sheet to import>
     * startRow:  <row to start the import from - used to skip header rows>
     * columnMap: <map of column letter from the sheet to key to use in the results>
     * @return a List of maps, one entry per row in the sheet, each row being a map with keys specified by the
     * columnMap config and values as found in the spreadsheet
     */
    List<Map> mapSheet(Workbook workbook, Map config) {
        FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator()
        Sheet sheet = workbook.getSheet(config.sheet)
        List<Map> results  = []
        for (int i=config.startRow; i<=sheet.getLastRowNum(); i++) {
            results << mapRow(config.columnMap, sheet.getRow(i), evaluator)
        }
        results
    }

    /**
     * https://stackoverflow.com/a/64083527
     * @param json
     * @param key
     * @param value
     * @return
     */
    Map convertDotNotationToObject(Map json, String key, value) {
        if (key.contains(".")) {
            String innerKey = key.substring(0, key.indexOf("."))
            String remaining = key.substring(key.indexOf(".") + 1)

            if (json.containsKey(innerKey)) {
                convertDotNotationToObject(json.get(innerKey), remaining, value)
            } else {
                Map innerJson = [:]
                json.put(innerKey, innerJson)
                convertDotNotationToObject(innerJson, remaining, value)
            }
        } else {
            json.put(key, value)
        }

        json
    }

    Map removeEmptyObjects (Map object) {
        List removeKeys = []
        object?.each { key, value ->
            if (value instanceof Map) {
                if (value.isEmpty() || allKeyValueOfObjectAreEmpty(value)) {
                    removeKeys.add(key)
                } else {
                    removeEmptyObjects(value)
                }
            }
        }

        removeKeys?.each { key ->
            object.remove(key)
        }

        object
    }

    boolean allKeyValueOfObjectAreEmpty(Map object) {
      object?.every { key, value ->
        value == null
      }
    }

    Map getDataHeaders(Sheet sheet) {
        int headerRowIndex  = 0
        Map headers = [:]
        Row row =  sheet.getRow(headerRowIndex)
        row.eachWithIndex { Cell column, int i ->
            headers << [(CellReference.convertNumToColString(i)) : getCellValue(column, null)]
        }

        headers
    }

    boolean looksLikeDate(String value) {
        value?.contains('/') || value.contains('-')
    }

    private Map mapRow(Map columnMap, Row row, FormulaEvaluator evaluator) {
        Map result = [:]
        String previousHeader = null
        columnMap.each {k, name ->
            Object value = getCellValue(row, k, evaluator)
            // If there is already a value for an element with the same name, it is a multi-select - convert the
            // result to a List then add the value.
            if (result[name] != null && previousHeader == name && !(result[name] instanceof List)) {
                result[name] = [result[name]]
            }
            if (result[name] instanceof List || previousHeader == name) {
                // Don't add blank cells to the list, the way the spreadsheet is setup there is a column per
                // distinct value for a multi-select.
                if (value) {
                    if (!result[name]) {
                        result[name] = []
                    }
                    result[name] << value
                }
            }
            else {
                result[name] = value
            }
            previousHeader = name
        }
        result
    }

    /** The cell param is expected to be a Cell or CellValue */
    private Object getCellValue(Cell cell, FormulaEvaluator evaluator, Object defaultValue = null) {
        if (!cell) {
            return defaultValue
        }
        Object value = defaultValue
        switch (cell.cellType) {
            case CellType.STRING:
                value = cell.getStringCellValue()
                break
            case CellType.NUMERIC:
                CellStyle cellStyle = cell.getCellStyle()
                String formatString = cellStyle.getDataFormatString()
                DataFormatter dataFormatter = new DataFormatter()
                String formattedCellValue = dataFormatter.formatCellValue(cell)
                Date date = cell.getDateCellValue()
                if(DateUtil.isCellDateFormatted(cell) && date) {
                    // first test for time. Assume all other cases are date.
                    if (formattedCellValue.contains(":")) {
                        SimpleDateFormat format = new SimpleDateFormat("hh:mm a") // format string for 12-hour clock
                        value = format.format(date)
                    }
                    else {
                        value = cell.getDateCellValue()
                        value = au.org.ala.ecodata.DateUtil.format(value)
                    }
                }
                else {
                    value = cell.getNumericCellValue()
                }
                break
            case CellType.FORMULA:
                CellValue evaluated = evaluator.evaluate(cell)
                value = getCellValue(evaluated, defaultValue)
                break
            case CellType.BLANK:
                value = ''
                break
            case CellType.ERROR:
            case CellType._NONE:
                value = null
                break
        }
        if (value instanceof String) {
            value = value.trim()
        }
        value
    }


    private Object getCellValue(CellValue cell, Object defaultValue = null) {
        if (!cell) {
            return defaultValue
        }
        Object value = defaultValue
        switch (cell.cellType) {
            case CellType.STRING:
                value = cell.getStringValue()
                break
            case CellType.NUMERIC:
                value = cell.getNumberValue()
                break
            case CellType.BLANK:
                value = ''
                break
            case CellType.ERROR:
            case CellType._NONE:
                value = null
                break
        }
        value
    }

    /**
     * Gets the value of the cell identified by the supplied column.
     */
    private Object getCellValue(Row row, String column, FormulaEvaluator evaluator, Object defaultValue = null) {
        Object value = defaultValue
        int columnIdx = CellReference.convertColStringToIndex(column)
        if (row && columnIdx >= 0 && row.lastCellNum > columnIdx) {
            Cell cell = row.getCell(columnIdx)
            value = getCellValue(cell, evaluator, defaultValue)
        }
        value
    }
}
