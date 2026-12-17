package com.metrokeyboard.tinyfix

import com.metrokeyboard.engine.tinyfix.AmbigCandidateQuery
import com.metrokeyboard.engine.tinyfix.CandidateKind
import com.metrokeyboard.engine.tinyfix.Correction
import com.metrokeyboard.engine.tinyfix.KnownMisspellings
import com.metrokeyboard.engine.tinyfix.SentenceResources
import com.metrokeyboard.engine.tinyfix.SentenceRules
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.fixNumberSuffix
import com.metrokeyboard.engine.tinyfix.rules.ProperNames.joinWithoutApostrophe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Port of tinyfix-tr src/sentence.test.ts (same fixtures, same expectations). */
class SentenceRulesTest {
    private val words = setOf(
        "merhaba", "ben", "geldim", "sonra", "gittik", "bugün", "çok", "güzel", "nasılsın", "iyiyim", "ahmet", "sınıf",
        "kez", "dosya", "site", "şeyler", "bir", "ne", "oldu", "dedi", "evet", "hayır", "gel", "hemen", "dün", "ilk",
        "istanbul", "uygulama", "inanılmaz", "ile", "bu", "aynı", "onlar",
    )
    private val isWord: (String) -> Boolean = { it in words }
    private val names = linkedMapOf(
        "bell" to "Bell", "hatay" to "Hatay", "cola" to "Cola", "ahmet" to "Ahmet", "istanbul" to "İstanbul", "türkçe" to "Türkçe",
    )
    private val stems = mapOf(
        "istanbula" to listOf("istanbul"),
        "ahmetle" to listOf("ahmet"),
        "türkçeyi" to listOf("türkçe"),
        "belli" to listOf("bel", "belli"),
        "hatayı" to listOf("hata"),
    )

    private fun apply(text: String, fixes: List<Correction>): String {
        val out = StringBuilder()
        var cursor = 0
        for (c in fixes) {
            out.append(text, cursor, c.start).append(c.replacement)
            cursor = c.end
        }
        return out.append(text.substring(cursor)).toString()
    }

    private fun fix(text: String, corrections: List<Correction> = emptyList()): String =
        apply(text, SentenceRules.applySentenceRules(text, corrections, isWord, { lower, _ -> names[lower] }, { stems[it] ?: emptyList() }))

    @Test
    fun missingSpaceAndCapitals() {
        assertEquals("Merhaba. Ben geldim", fix("merhaba.ben geldim"))
        assertEquals("Nasılsın? İyiyim", fix("nasılsın?iyiyim"))
        assertEquals("Gel! Hemen", fix("gel!hemen"))
        assertEquals("Dün geldim. Sonra gittik.", fix("dün geldim. sonra gittik."))
        assertEquals("Evet. İlk kez", fix("evet. ilk kez"))
        assertEquals("Bugün çok güzel.", fix("Bugün çok güzel."))
        assertEquals("“Ne oldu?” dedi.", fix("“ne oldu?” dedi."))
    }

    @Test
    fun abbreviationsNumbersEllipsesAddresses() {
        assertEquals("Dr. Ahmet geldi", fix("Dr. ahmet geldi"))
        assertEquals("Bir dr. lazım", fix("Bir dr. lazım"))
        assertEquals("Dr. ali geldi", fix("Dr. ali geldi"))
        assertEquals("Kalem, defter vb. şeyler aldık", fix("Kalem, defter vb. şeyler aldık"))
        assertEquals("Bu 3. sınıf, ilk kez geldim.", fix("Bu 3. sınıf, ilk kez geldim."))
        assertEquals("Değer 3.5 oldu", fix("Değer 3.5 oldu"))
        assertEquals("Bilmiyorum... belki gelir", fix("Bilmiyorum... belki gelir"))
        assertEquals("Bilmiyorum… belki gelir", fix("Bilmiyorum… belki gelir"))
        assertEquals("Siteye tdkai.halid.dev üzerinden girin", fix("Siteye tdkai.halid.dev üzerinden girin"))
        assertEquals("Bunu dosya.pdf olarak gönder", fix("Bunu dosya.pdf olarak gönder"))
        assertEquals("Bkz. site.com adresi", fix("Bkz. site.com adresi"))
        assertEquals("ahmet@site.com yazdı", fix("ahmet@site.com yazdı"))
        assertEquals("A. Yılmaz geldi. Sonra gittik", fix("A. Yılmaz geldi. sonra gittik"))
        assertEquals("iPhone aldım", fix("iPhone aldım"))
        assertEquals("XVIII. yüzyıl boyunca", fix("XVIII. yüzyıl boyunca"))
        assertEquals("Hızı 217 km. yaptı", fix("Hızı 217 km. yaptı"))
        assertEquals("Frekans 5.75 MHz. tir", fix("Frekans 5.75 MHz. tir"))
        assertEquals("Ruiz & Pav. ex Dunal", fix("Ruiz & Pav. ex Dunal"))
        assertEquals("Filipina Hola! magazin dergisi", fix("Filipina Hola! magazin dergisi"))
        assertEquals("Merhaba! Nasılsın", fix("Merhaba! nasılsın"))
        assertEquals("Hey Ocean! ve diğerleri", fix("Hey Ocean! ve diğerleri"))
        assertEquals("ს. ყაუხჩიშვილი. ბერძნული", fix("ს. ყაუხჩიშვილი. ბერძნული"))
        assertEquals("Adres abc.def olsun", fix("Adres abc.def olsun"))
    }

    @Test
    fun properNames() {
        assertEquals("Dün Ahmet ile İstanbul'a gittik.", fix("Dün ahmet ile istanbula gittik."))
        assertEquals("Bunu Ahmet'e sor, Türkçe biliyor.", fix("Bunu ahmet'e sor, türkçe biliyor."))
        assertEquals("Bu Ahmet'le ilgili", fix("Bu ahmetle ilgili"))
        assertEquals("Bugün Dr. Ahmet geldi", fix("Bugün dr. ahmet geldi"))
        assertEquals("Onlar Türkçeyi seviyor", fix("Onlar türkçeyi seviyor"))
        assertEquals("Bu belli değil", fix("Bu belli değil"))
        assertEquals("Aynı hatayı yaptım", fix("Aynı hatayı yaptım"))
        assertEquals("Bir pina colada istedim", fix("Bir pina colada istedim"))
        assertEquals("Adres istanbul.com olsun", fix("Adres istanbul.com olsun"))
        assertEquals("Jyutping: ahmet2 olur", fix("Jyutping: ahmet2 olur"))
        assertEquals("Bu \"i\" harfi", fix("Bu \"i\" harfi"))
    }

    @Test
    fun mergeWithOtherFix() {
        assertEquals("Çok güzel", fix("cok güzel", listOf(Correction(0, 3, "cok", "çok", CandidateKind.MARKS, 0.0))))
        assertEquals("Merhaba. Çok güzel", fix("merhaba.cok güzel", listOf(Correction(8, 11, "cok", "çok", CandidateKind.MARKS, 0.0))))
    }

    @Test
    fun numberSuffixesAndSoftening() {
        assertEquals("te", fixNumberSuffix("1985", "te", false))
        assertEquals("te", fixNumberSuffix("1985", "de", false))
        assertEquals("te", fixNumberSuffix("1985", "de", true))
        assertNull(fixNumberSuffix("1985", "te", true))
        assertEquals("te", fixNumberSuffix("2023", "de", false))
        assertEquals("lere", fixNumberSuffix("80", "lere", false))
        assertEquals("nci", fixNumberSuffix("2", "nci", false))
        assertEquals("da", fixNumberSuffix("30", "da", false))
        assertNull(fixNumberSuffix("5", "cm", false))
        assertNull(fixNumberSuffix("3", "a", false))
        assertNull(fixNumberSuffix("20", "px", false))

        val morphWords = setOf("kitabı", "ağaca", "tutarlılığı")
        val isMorph: (String) -> Boolean = { it in morphWords }
        assertEquals("Hristiyanlığın", joinWithoutApostrophe("Hristiyanlık", "ın", isMorph))
        assertEquals("Atatürkçülüğün", joinWithoutApostrophe("Atatürkçülük", "ün", isMorph))
        assertEquals("Başbakanlığa", joinWithoutApostrophe("Başbakanlık", "a", isMorph))
        assertEquals("kitabı", joinWithoutApostrophe("kitap", "ı", isMorph))
        assertEquals("ağaca", joinWithoutApostrophe("ağaç", "a", isMorph))
        assertEquals("Türklerin", joinWithoutApostrophe("Türkler", "in", isMorph))
    }

    private val known = KnownMisspellings.fromTsv(
        listOf(
            "şili\tŞili\t0\t5000\tNAME",
            "dicle\tDicle\t0\t5000\tNAME",
            "sırp\tSırp\t0\t5000\tNAME",
            "yahudi\tYahudi\t0\t5000\tNAME",
            "londra\tLondra\t0\t10000\tNAME",
            "eskimo\tEskimo\t0\t2000\tNAME",
            "hacettepe\tHacettepe\t0\t5000\tNAME",
            "boğaziçi\tBoğaziçi\t0\t8000\tNAME",
            "fransızca\tFransızca\tnoapos\t10000\tNAME",
            "mustafa\tMustafa\t0\t30000\tNAME",
            "murat\tMurat\t0\t20000\tNAME",
            "volvo\tVolvo\t0\t700\tNAME",
            "ptt\tPTT\t0\t5000\tACRO",
            "mustafa\tMustafa\t0\t500\tGIVEN",
            "murat\tMurat\t0\t500\tGIVEN",
            "eren\tEren\t0\t500\tGIVEN",
            "okan\tOkan\t0\t500\tGIVEN",
            "barış\tBarış\t0\t500\tGIVEN",
            "savaş\tSavaş\t0\t500\tGIVEN",
            "güneş\tGüneş\t0\t500\tGIVEN",
            "okan\tOkan\t0\t500\tSURNAME",
            "manço\tManço\t0\t500\tSURNAME",
            "yıldız\tYıldız\t0\t0\tAMBIG",
            "savaş\tSavaş\t0\t0\tAMBIG",
            "güneş\tGüneş\t0\t0\tAMBIG",
            "eren\tEren\t0\t0\tAMBIG",
        ).joinToString("\n"),
    )
    private val morphSet = setOf(
        "sunucuların", "eren", "sona", "savaşa", "savaş", "güneş", "sokağıdır", "kış", "uykusuna", "yattı",
        "eski", "çağ", "astronomlarının", "orta", "güney", "kulübü", "partisini", "komisyonu", "elçiliği",
        "müdürü", "başkanı", "odası", "köy", "iletişim", "bölümünden", "öğretmenler", "günü",
    )
    private val counts = mapOf(
        "murat'ın" to 800.0, "muratın" to 10.0, "sunucuların" to 120.0, "volvo" to 698.0, "weisse" to 38.0, "sharks" to 79.0,
    )
    private val capShares = mapOf("volvo" to 0.5, "weisse" to 0.78, "sharks" to 0.82)
    private val pairs = mapOf("sona eren" to 400.0)

    private fun fixFull(text: String, collectAmbig: MutableList<AmbigCandidateQuery>? = null): String {
        val res = SentenceResources(
            known = known,
            isMorphWord = { it in morphSet },
            count = { counts[it] ?: 0.0 },
            capitalShare = { capShares[it] ?: 0.0 },
            pair = { a, b -> pairs["$a $b"] ?: 0.0 },
            collectAmbig = collectAmbig,
        )
        return apply(text, SentenceRules.applySentenceRules(text, emptyList(), { it in morphSet }, { w, _ -> known.nameFor(w) }, { null }, res))
    }

    @Test
    fun fullEngineGuards() {
        assertEquals("Gezegen adı çünkü eski çağ astronomlarının kayıtlarından gelir.", fixFull("Gezegen adı çünkü eski çağ astronomlarının kayıtlarından gelir."))
        assertEquals("Eski Çağ'ın uygarlıkları incelendi.", fixFull("eski çağın uygarlıkları incelendi."))
        assertEquals("İlk Çağ yazının icadıyla başladı.", fixFull("İlk çağ yazının icadıyla başladı."))
        assertEquals("Annesi daha sonra Bremen Sanat Müzesi müdürü ressam Carl Horn ile evlendi.", fixFull("Annesi daha sonra Bremen Sanat Müzesi müdürü ressam Carl Horn ile evlendi."))
        assertEquals("Eski Azerbaycan Millî Meclisi başkanı Resul Guliyev konuştu.", fixFull("Eski Azerbaycan Millî Meclisi başkanı Resul Guliyev konuştu."))
        assertEquals("Türk Dil Kurumu Başkanı'na dilekçe verdik.", fixFull("Türk Dil Kurumu başkanına dilekçe verdik."))
        assertEquals("Türk Dil Kurumu Başkanı açıklama yaptı.", fixFull("Türk Dil Kurumu başkanı açıklama yaptı."))
        assertEquals("Hayvancılık ise ağırlıkla orta Şili ve güney Şili’nin kuzey kısımlarında yapılır.", fixFull("Hayvancılık ise ağırlıkla orta Şili ve güney Şili’nin kuzey kısımlarında yapılır."))
        assertEquals("Uçak güneybatıdan güney Hint Okyanusu'na doğru ilerledi.", fixFull("Uçak güneybatıdan güney Hint Okyanusu'na doğru ilerledi."))
        assertEquals("Batı Anadolu kıyılarında zeytinlikler yaygın.", fixFull("batı anadolu kıyılarında zeytinlikler yaygın."))
        assertEquals("Dicle Gençlik kulübü sezon sonunda ligden çekilmiştir.", fixFull("Dicle Gençlik kulübü sezon sonunda ligden çekilmiştir."))
        assertEquals("Parti, Sırp Listesi partisini eleştirdi.", fixFull("Parti, Sırp Listesi partisini eleştirdi."))
        assertEquals("Eike Geisel, Yahudi kültür Birliği hakkında belgeseller yayınladı.", fixFull("Eike Geisel, Yahudi kültür Birliği hakkında belgeseller yayınladı."))
        assertEquals("Millî Eğitim Özel İhtisas komisyonu raporu yayımlandı.", fixFull("Millî Eğitim Özel İhtisas komisyonu raporu yayımlandı."))
        assertEquals("Paşa, Londra Büyük elçiliği esnasında çalıştı.", fixFull("Paşa, Londra Büyük elçiliği esnasında çalıştı."))
        assertEquals("Sonraki 3 yıl ise PTT genel müdürlüğünde avukatlık yaptı.", fixFull("Sonraki 3 yıl ise PTT genel müdürlüğünde avukatlık yaptı."))
        assertEquals("Aslında Boston Üniversitesi iletişim bölümünden mezun oldum.", fixFull("Aslında Boston Üniversitesi iletişim bölümünden mezun oldum."))
        assertEquals("Şenlikler eskiden Eskimo köy odası içinde olurdu.", fixFull("Şenlikler eskiden Eskimo köy odası içinde olurdu."))
        assertEquals("Boğaziçi Üniversitesinde yüksek lisans yapıyor.", fixFull("Boğaziçi üniversitesinde yüksek lisans yapıyor."))
        assertEquals("Pastayı köşedeki Yıldız Pastanesinden aldım.", fixFull("Pastayı köşedeki yıldız pastanesinden aldım."))
        assertEquals("Mekân Atatürk Lisesinin sokağıdır.", fixFull("Mekân Atatürk Lisesi’nin sokağıdır."))
        assertEquals("Sezon sonunda sözleşmesi sona eren Okan Buruk takımdan ayrıldı.", fixFull("Sezon sonunda sözleşmesi sona eren Okan Buruk takımdan ayrıldı."))
        assertEquals("Çocukken Barış Manço'nun şarkılarını dinlerdik.", fixFull("Çocukken barış Manço'nun şarkılarını dinlerdik."))
        assertEquals("Bugün öğretmenler günü, çiçek almam lazım.", fixFull("Bugün öğretmenler günü, çiçek almam lazım."))
        assertEquals("Öğretmenler günü için sınıfımızla küçük bir sürpriz hazırladık.", fixFull("Öğretmenler günü için sınıfımızla küçük bir sürpriz hazırladık."))
        assertEquals("Öğretmenler Günü kutlu olsun!", fixFull("Öğretmenler günü kutlu olsun!"))
        assertEquals("Gaziler Günü töreninde müdürümüz konuştu.", fixFull("gaziler günü töreninde müdürümüz konuştu."))
        assertEquals("Ayılar kış uykusuna yattı.", fixFull("Ayılar kış uykusuna yattı."))
        assertEquals("Dün akşam Kış Uykusu filmini izledim.", fixFull("Dün akşam kış uykusu filmini izledim."))
        assertEquals("Sharks'ların yapması gereken tek şey topu tutmak.", fixFull("Sharks'ların yapması gereken tek şey topu tutmak."))
        assertEquals("O aptal Volvo'ları bozulup duruyor.", fixFull("O aptal Volvo'ları bozulup duruyor."))
        assertEquals("Hacettepe Üniversitesinde görev yaptı.", fixFull("Hacettepe Üniversitesi'nde görev yaptı."))
        assertEquals("Eserleri Fransızcaya çevrildi.", fixFull("Eserleri Fransızca'ya çevrildi."))
        assertEquals("Modern Berliner Weisseler üretilir.", fixFull("Modern Berliner Weisse'ler üretilir."))
        assertEquals("Kaynak olabilecek sunucuların adresleri belli.", fixFull("Kaynak olabilecek sunucu'ların adresleri belli."))
        assertEquals("Yangından sonra Mustafa Ağa'nın babası geldi.", fixFull("Yangından sonra Mustafa ağa'nın babası geldi."))
        assertEquals("Murat'ın oğlu uzun süre hüküm sürmüştür.", fixFull("Muratın oğlu uzun süre hüküm sürmüştür."))
        assertEquals("Bu adıma \"tick\" adı verilir. (başka bir deyişle, dağılım sonucudur).", fixFull("Bu adıma \"tick\" adı verilir. (başka bir deyişle, dağılım sonucudur)."))
        val ambig1 = ArrayList<AmbigCandidateQuery>()
        fixFull("Helyum (Yunanca \"güneş\" anlamına gelen helios), kimyasal elementtir.", ambig1)
        assertFalse(ambig1.any { it.base == "güneş" })
        val ambig2 = ArrayList<AmbigCandidateQuery>()
        fixFull("Olay, savaşa neden olduğu için, savaş başladıktan sonra arttı.", ambig2)
        assertFalse(ambig2.any { it.base == "savaşa" || it.base == "savaş" })
    }
}
