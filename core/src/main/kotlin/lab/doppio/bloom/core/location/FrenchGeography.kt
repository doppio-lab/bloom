package lab.doppio.bloom.core.location

import java.text.Normalizer

/** Accents removed, case kept: "Île-de-France" becomes "Ile-de-France". */
internal fun fold(text: String): String =
    Normalizer.normalize(text.replace("œ", "oe").replace("Œ", "OE").replace("æ", "ae"), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

/** The form names are looked up by: lower case, no accents, words separated by one space, "St" spelled out. */
internal fun key(text: String): String =
    fold(text).lowercase().replace(Regex("[^a-z0-9]+"), " ").trim().replace(Regex("\\bst\\b"), "saint").replace(Regex("\\bste\\b"), "sainte")

internal data class Department(val code: String, val name: String, val region: String)

internal data class FrenchCity(val name: String, val department: String?)

internal data class ForeignCity(val name: String, val country: String)

/** The administrative geography of France, and the cities and countries a job posting is likely to name. */
internal object Geography {
    private fun departments(region: String, vararg entries: String) = entries.map { e ->
        Department(e.substringBefore(' '), e.substringAfter(' '), region)
    }

    val departments: List<Department> =
        departments("Auvergne-Rhône-Alpes", "01 Ain", "03 Allier", "07 Ardèche", "15 Cantal", "26 Drôme", "38 Isère", "42 Loire", "43 Haute-Loire", "63 Puy-de-Dôme", "69 Rhône", "73 Savoie", "74 Haute-Savoie") +
            departments("Bourgogne-Franche-Comté", "21 Côte-d'Or", "25 Doubs", "39 Jura", "58 Nièvre", "70 Haute-Saône", "71 Saône-et-Loire", "89 Yonne", "90 Territoire de Belfort") +
            departments("Bretagne", "22 Côtes-d'Armor", "29 Finistère", "35 Ille-et-Vilaine", "56 Morbihan") +
            departments("Centre-Val de Loire", "18 Cher", "28 Eure-et-Loir", "36 Indre", "37 Indre-et-Loire", "41 Loir-et-Cher", "45 Loiret") +
            departments("Corse", "2A Corse-du-Sud", "2B Haute-Corse") +
            departments("Grand Est", "08 Ardennes", "10 Aube", "51 Marne", "52 Haute-Marne", "54 Meurthe-et-Moselle", "55 Meuse", "57 Moselle", "67 Bas-Rhin", "68 Haut-Rhin", "88 Vosges") +
            departments("Hauts-de-France", "02 Aisne", "59 Nord", "60 Oise", "62 Pas-de-Calais", "80 Somme") +
            departments("Île-de-France", "75 Paris", "77 Seine-et-Marne", "78 Yvelines", "91 Essonne", "92 Hauts-de-Seine", "93 Seine-Saint-Denis", "94 Val-de-Marne", "95 Val-d'Oise") +
            departments("Normandie", "14 Calvados", "27 Eure", "50 Manche", "61 Orne", "76 Seine-Maritime") +
            departments("Nouvelle-Aquitaine", "16 Charente", "17 Charente-Maritime", "19 Corrèze", "23 Creuse", "24 Dordogne", "33 Gironde", "40 Landes", "47 Lot-et-Garonne", "64 Pyrénées-Atlantiques", "79 Deux-Sèvres", "86 Vienne", "87 Haute-Vienne") +
            departments("Occitanie", "09 Ariège", "11 Aude", "12 Aveyron", "30 Gard", "31 Haute-Garonne", "32 Gers", "34 Hérault", "46 Lot", "48 Lozère", "65 Hautes-Pyrénées", "66 Pyrénées-Orientales", "81 Tarn", "82 Tarn-et-Garonne") +
            departments("Pays de la Loire", "44 Loire-Atlantique", "49 Maine-et-Loire", "53 Mayenne", "72 Sarthe", "85 Vendée") +
            departments("Provence-Alpes-Côte d'Azur", "04 Alpes-de-Haute-Provence", "05 Hautes-Alpes", "06 Alpes-Maritimes", "13 Bouches-du-Rhône", "83 Var", "84 Vaucluse") +
            // Overseas departments and collectivities: each is its own region
            listOf(
                "971" to "Guadeloupe", "972" to "Martinique", "973" to "Guyane", "974" to "La Réunion", "975" to "Saint-Pierre-et-Miquelon",
                "976" to "Mayotte", "977" to "Saint-Barthélemy", "978" to "Saint-Martin", "986" to "Wallis-et-Futuna",
                "987" to "Polynésie française", "988" to "Nouvelle-Calédonie",
            ).map { (code, name) -> Department(code, name, name) }

    val departmentByCode: Map<String, Department> = departments.associateBy { it.code }

    /** Names as written in the text. Paris is left to the city table, where it also carries its department. */
    val departmentByKey: Map<String, Department> = departments.filter { it.code != "75" }.associateBy { key(it.name) }

    val regions: List<String> = departments.map { it.region }.distinct()

    /** Current regions, their usual short forms and the regions merged in 2016. */
    val regionByKey: Map<String, String> = buildMap {
        regions.forEach { put(key(it), it) }
        put("ile de france", "Île-de-France"); put("idf", "Île-de-France"); put("region parisienne", "Île-de-France")
        put("paca", "Provence-Alpes-Côte d'Azur"); put("provence alpes cote d azur", "Provence-Alpes-Côte d'Azur")
        put("reunion", "La Réunion"); put("ile de la reunion", "La Réunion"); put("polynesie francaise", "Polynésie française")
        put("rhone alpes", "Auvergne-Rhône-Alpes"); put("auvergne", "Auvergne-Rhône-Alpes")
        put("aquitaine", "Nouvelle-Aquitaine"); put("limousin", "Nouvelle-Aquitaine"); put("poitou charentes", "Nouvelle-Aquitaine")
        put("midi pyrenees", "Occitanie"); put("languedoc roussillon", "Occitanie")
        put("nord pas de calais", "Hauts-de-France"); put("picardie", "Hauts-de-France")
        put("alsace", "Grand Est"); put("lorraine", "Grand Est"); put("champagne ardenne", "Grand Est")
        put("basse normandie", "Normandie"); put("haute normandie", "Normandie")
        put("bourgogne", "Bourgogne-Franche-Comté"); put("franche comte", "Bourgogne-Franche-Comté")
    }

    private fun cities(vararg entries: String): List<Pair<String, FrenchCity>> = entries.map { e ->
        val name = e.substringBefore('|')
        val dept = e.substringAfter('|', "").ifEmpty { null }
        key(name) to FrenchCity(name, dept)
    }

    /** Cities where a mobile team or a public buyer is likely to sit, with their department. */
    val frenchCities: Map<String, FrenchCity> = (
        cities(
            "Paris|75", "Marseille|13", "Lyon|69", "Toulouse|31", "Nice|06", "Nantes|44", "Montpellier|34", "Strasbourg|67", "Bordeaux|33",
            "Lille|59", "Rennes|35", "Reims|51", "Saint-Étienne|42", "Le Havre|76", "Toulon|83", "Grenoble|38", "Dijon|21", "Angers|49",
            "Nîmes|30", "Villeurbanne|69", "Clermont-Ferrand|63", "Le Mans|72", "Aix-en-Provence|13", "Brest|29", "Tours|37", "Amiens|80",
            "Limoges|87", "Annecy|74", "Perpignan|66", "Boulogne-Billancourt|92", "Metz|57", "Besançon|25", "Orléans|45", "Rouen|76",
            "Mulhouse|68", "Caen|14", "Nancy|54", "Saint-Denis", "Argenteuil|95", "Montreuil|93", "Roubaix|59", "Tourcoing|59",
            "Nanterre|92", "Vitry-sur-Seine|94", "Créteil|94", "Avignon|84", "Poitiers|86", "Versailles|78", "Courbevoie|92",
            "Asnières-sur-Seine|92", "Colombes|92", "Aubervilliers|93", "Rueil-Malmaison|92", "Antibes|06", "Cannes|06", "La Rochelle|17",
            "Pau|64", "Calais|62", "Béziers|34", "Saint-Nazaire|44", "Colmar|68", "Mérignac|33", "Issy-les-Moulineaux|92",
            "Levallois-Perret|92", "Neuilly-sur-Seine|92", "Clichy|92", "Montrouge|92", "Saint-Ouen|93", "Puteaux|92", "La Défense|92",
            "Massy|91", "Évry|91", "Palaiseau|91", "Cergy|95", "Pontoise|95", "Saint-Quentin-en-Yvelines|78", "Vannes|56", "Lorient|56",
            "Quimper|29", "Troyes|10", "Valence|26", "Chambéry|73", "Bourges|18", "Ajaccio|2A", "Bastia|2B", "Saint-Malo|35",
            "Sophia Antipolis|06", "Lannion|22", "Laval|53", "Niort|79", "Angoulême|16", "Dunkerque|59", "Villeneuve-d'Ascq|59",
            "Pessac|33", "Labège|31", "Blagnac|31", "Meylan|38", "Échirolles|38", "Saint-Priest|69", "Vénissieux|69", "Écully|69", "Bron|69",
            "Charleville-Mézières|08", "Épinal|88", "Cholet|49", "Arras|62", "Beauvais|60", "Compiègne|60", "Évreux|27", "Chartres|28",
            "Blois|41", "Tarbes|65", "Albi|81", "Castres|81", "Montauban|82", "Rodez|12", "Cahors|46", "Agen|47", "Mont-de-Marsan|40",
            "Bayonne|64", "Biarritz|64", "Brive-la-Gaillarde|19", "Périgueux|24", "Montélimar|26", "Gap|05", "Fort-de-France|972",
            "Pointe-à-Pitre|971", "Cayenne|973", "Saint-Pierre|974", "Mamoudzou|976", "Noumea|988",
        ) + cities("Nouméa|988")
        ).toMap()

    /** Cities outside France that appear on the job boards Bloom reads, with their country. */
    val foreignCities: Map<String, ForeignCity> = buildMap {
        fun add(country: String, vararg names: String) = names.forEach { put(key(it), ForeignCity(it, country)) }
        add("DE", "Berlin", "Munich", "München", "Hamburg", "Frankfurt", "Cologne", "Köln", "Düsseldorf", "Stuttgart", "Leipzig")
        add("GB", "London", "Manchester", "Edinburgh", "Birmingham", "Bristol", "Cambridge", "Glasgow", "Leeds")
        add("IE", "Dublin", "Cork")
        add("ES", "Madrid", "Barcelona", "Valencia", "Seville", "Málaga")
        add("PT", "Lisbon", "Lisboa", "Porto")
        add("IT", "Rome", "Roma", "Milan", "Milano", "Turin", "Torino")
        add("NL", "Amsterdam", "Rotterdam", "Utrecht", "Eindhoven")
        add("BE", "Brussels", "Bruxelles", "Antwerp", "Liège", "Ghent")
        add("CH", "Geneva", "Genève", "Zurich", "Zürich", "Lausanne", "Basel")
        add("LU", "Luxembourg")
        add("MC", "Monaco")
        add("CA", "Montreal", "Montréal", "Toronto", "Vancouver", "Ottawa", "Québec", "Quebec", "Calgary")
        add("US", "New York", "San Francisco", "Seattle", "Austin", "Boston", "Chicago", "Los Angeles", "San Diego", "Denver", "Atlanta", "Miami")
        add("BR", "São Paulo", "Sao Paulo", "Rio de Janeiro")
        add("MX", "Mexico City", "Guadalajara")
        add("IN", "Bangalore", "Bengaluru", "Mumbai", "Delhi", "New Delhi", "Pune", "Hyderabad", "Chennai", "Gurgaon", "Noida")
        add("PL", "Warsaw", "Varsovie", "Krakow", "Kraków", "Wroclaw", "Gdansk")
        add("RO", "Bucharest", "Bucarest", "Cluj-Napoca")
        add("CZ", "Prague")
        add("AT", "Vienna", "Wien")
        add("HU", "Budapest")
        add("BG", "Sofia")
        add("EE", "Tallinn")
        add("LV", "Riga")
        add("LT", "Vilnius")
        add("SE", "Stockholm", "Gothenburg")
        add("DK", "Copenhagen", "Copenhague")
        add("NO", "Oslo")
        add("FI", "Helsinki")
        add("GR", "Athens", "Athènes")
        add("TR", "Istanbul")
        add("UA", "Kyiv", "Kiev")
        add("RS", "Belgrade")
        add("HR", "Zagreb")
        add("AE", "Dubai", "Abu Dhabi")
        add("IL", "Tel Aviv")
        add("SG", "Singapore", "Singapour")
        add("JP", "Tokyo")
        add("AU", "Sydney", "Melbourne")
        add("MA", "Casablanca", "Rabat")
        add("TN", "Tunis")
        add("DZ", "Alger")
        add("SN", "Dakar")
        add("CI", "Abidjan")
        add("NG", "Lagos")
        add("KE", "Nairobi")
        add("EG", "Cairo", "Le Caire")
    }

    /** Country names, in English and in French, to ISO 3166-1 alpha-2. */
    val countryByKey: Map<String, String> = buildMap {
        fun add(code: String, vararg names: String) = names.forEach { put(key(it), code) }
        add("FR", "France", "République française", "Hexagone", "Toute la France", "Partout en France", "France métropolitaine")
        add("DE", "Germany", "Allemagne", "Deutschland")
        add("GB", "United Kingdom", "UK", "Great Britain", "Royaume-Uni", "England", "Angleterre", "Scotland", "Écosse", "Wales")
        add("IE", "Ireland", "Irlande")
        add("ES", "Spain", "Espagne", "España")
        add("PT", "Portugal")
        add("IT", "Italy", "Italie", "Italia")
        add("BE", "Belgium", "Belgique", "België")
        add("NL", "Netherlands", "The Netherlands", "Pays-Bas", "Holland")
        add("CH", "Switzerland", "Suisse", "Schweiz")
        add("LU", "Luxembourg")
        add("MC", "Monaco")
        add("US", "USA", "United States", "United States of America", "États-Unis", "Etats-Unis")
        add("CA", "Canada")
        add("BR", "Brazil", "Brésil", "Brasil")
        add("MX", "Mexico", "Mexique")
        add("IN", "India", "Inde")
        add("PL", "Poland", "Pologne")
        add("RO", "Romania", "Roumanie")
        add("CZ", "Czechia", "Czech Republic", "République tchèque")
        add("AT", "Austria", "Autriche")
        add("SE", "Sweden", "Suède")
        add("DK", "Denmark", "Danemark")
        add("NO", "Norway", "Norvège")
        add("FI", "Finland", "Finlande")
        add("GR", "Greece", "Grèce")
        add("HU", "Hungary", "Hongrie")
        add("BG", "Bulgaria", "Bulgarie")
        add("EE", "Estonia", "Estonie")
        add("LV", "Latvia", "Lettonie")
        add("LT", "Lithuania", "Lituanie")
        add("UA", "Ukraine")
        add("RS", "Serbia", "Serbie")
        add("HR", "Croatia", "Croatie")
        add("TR", "Turkey", "Turquie")
        add("MA", "Morocco", "Maroc")
        add("TN", "Tunisia", "Tunisie")
        add("DZ", "Algeria", "Algérie")
        add("SN", "Senegal", "Sénégal")
        add("CI", "Côte d'Ivoire", "Ivory Coast")
        add("AE", "UAE", "United Arab Emirates", "Émirats arabes unis")
        add("IL", "Israel", "Israël")
        add("SG", "Singapore", "Singapour")
        add("JP", "Japan", "Japon")
        add("AU", "Australia", "Australie")
        add("CN", "China", "Chine")
    }

    /** Codes as an upper case token: "FR", "FRA". Words that are also common ("IT", "IN", "NO", "AT") are left out. */
    val countryByCode: Map<String, String> = mapOf(
        "FR" to "FR", "FRA" to "FR", "DE" to "DE", "DEU" to "DE", "GB" to "GB", "UK" to "GB", "GBR" to "GB", "ES" to "ES", "ESP" to "ES",
        "PT" to "PT", "PRT" to "PT", "BE" to "BE", "BEL" to "BE", "NL" to "NL", "NLD" to "NL", "CH" to "CH", "CHE" to "CH", "LU" to "LU",
        "LUX" to "LU", "US" to "US", "USA" to "US", "CA" to "CA", "CAN" to "CA", "IE" to "IE", "IRL" to "IE", "PL" to "PL", "POL" to "PL",
        "RO" to "RO", "CZ" to "CZ", "SE" to "SE", "DK" to "DK", "FI" to "FI", "MA" to "MA", "TN" to "TN", "BR" to "BR", "MX" to "MX",
        "AU" to "AU", "JP" to "JP", "SG" to "SG", "AE" to "AE", "IL" to "IL", "TR" to "TR", "GR" to "GR", "ITA" to "IT",
    )

    /** Scopes that say nothing about a place. */
    val ignored: Set<String> = setOf(
        "emea", "europe", "eu", "european union", "global", "international", "multiple locations", "several locations", "multiple",
        "various", "plusieurs lieux", "tbd", "n a", "na", "other", "autre", "non precise", "non renseigne",
    )
}
