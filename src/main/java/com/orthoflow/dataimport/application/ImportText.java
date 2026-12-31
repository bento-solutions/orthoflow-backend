package com.orthoflow.dataimport.application;

import java.util.HashMap;
import java.util.Map;

/**
 * What the import says to people, in the three languages of the app. Written for someone who does not know
 * what a CSV is: what happened, and what to do next.
 */
public final class ImportText {

    private static final Map<String, String[]> TEXTS = new HashMap<>();

    static {
        // The file itself.
        put("emptyFile", "Ce fichier est vide. Ouvrez-le pour vérifier qu'il contient bien votre liste, puis réessayez.",
                "This file is empty. Open it to check that your list is in it, then try again.",
                "هذا الملف فارغ. افتحه للتأكد من أنه يحتوي على قائمتك ثم أعد المحاولة.");
        put("unreadable", "Ce fichier ne peut pas être lu : il est peut-être abîmé. Ouvrez-le dans Excel, faites « Enregistrer sous » au format Excel (.xlsx), puis déposez le nouveau fichier.",
                "This file cannot be read: it may be damaged. Open it in Excel, choose \"Save as\" Excel (.xlsx), then drop in the new file.",
                "تعذرت قراءة هذا الملف، وقد يكون تالفًا. افتحه في Excel واختر «حفظ باسم» بصيغة Excel (.xlsx) ثم ضع الملف الجديد هنا.");
        put("tooBig", "Ce fichier est trop gros. Partagez la liste en plusieurs fichiers et importez-les l'un après l'autre.",
                "This file is too big. Split the list into several files and import them one after the other.",
                "هذا الملف كبير جدًا. قسّم القائمة إلى عدة ملفات واستوردها واحدًا تلو الآخر.");
        put("tooManyRows", "Ce fichier contient {0} lignes ; on peut en importer {1} à la fois. Partagez la liste en plusieurs fichiers.",
                "This file has {0} lines; {1} can be imported at a time. Split the list into several files.",
                "يحتوي هذا الملف على {0} سطرًا، ويمكن استيراد {1} في كل مرة. قسّم القائمة إلى عدة ملفات.");
        put("picture", "C'est une photo : Vocaldent ne peut pas y lire une liste. Il faut le fichier d'origine (Excel, Word ou PDF). Si vous n'avez que du papier, remplissez notre modèle Excel.",
                "This is a picture: Vocaldent cannot read a list from it. Use the original file (Excel, Word or PDF). If you only have paper, fill in our Excel template.",
                "هذه صورة، ولا يستطيع Vocaldent قراءة قائمة منها. استعمل الملف الأصلي (Excel أو Word أو PDF). إذا كان لديك ورق فقط، فاملأ نموذج Excel الخاص بنا.");
        put("scannedPdf", "Ce PDF est un document scanné (une photo) : il ne contient pas de texte à lire. Il faut le fichier d'origine, ou remplir notre modèle Excel.",
                "This PDF is a scan (a picture): it has no text to read. Use the original file, or fill in our Excel template.",
                "ملف PDF هذا عبارة عن مسح ضوئي (صورة) ولا يحتوي على نص. استعمل الملف الأصلي أو املأ نموذج Excel الخاص بنا.");
        put("database", "C'est la base de données d'un logiciel, pas une liste. Dans votre ancien logiciel, cherchez « Exporter » ou « Export Excel » sur la liste des patients, puis déposez ici le fichier obtenu.",
                "This is a program's database, not a list. In your old software, look for \"Export\" or \"Export to Excel\" on the patient list, then drop that file here.",
                "هذه قاعدة بيانات برنامج وليست قائمة. في برنامجك القديم، ابحث عن «تصدير» أو «تصدير إلى Excel» في قائمة المرضى ثم ضع الملف الناتج هنا.");
        put("protected", "Ce fichier est protégé par un mot de passe. Ouvrez-le, enlevez le mot de passe, enregistrez-le, puis réessayez.",
                "This file is locked with a password. Open it, remove the password, save it, then try again.",
                "هذا الملف محمي بكلمة مرور. افتحه وأزل كلمة المرور واحفظه ثم أعد المحاولة.");
        put("oldWord", "C'est un ancien document Word. Ouvrez-le dans Word, faites « Enregistrer sous » au format « Document Word (.docx) », puis déposez le nouveau fichier.",
                "This is an old Word document. Open it in Word, choose \"Save as\" \"Word document (.docx)\", then drop in the new file.",
                "هذا مستند Word قديم. افتحه في Word واختر «حفظ باسم» بصيغة (.docx) ثم ضع الملف الجديد.");
        put("binaryExcel", "Ce format d'Excel (.xlsb) ne peut pas être lu. Ouvrez-le dans Excel, faites « Enregistrer sous » au format « Classeur Excel (.xlsx) », puis déposez le nouveau fichier.",
                "This Excel format (.xlsb) cannot be read. Open it in Excel, choose \"Save as\" \"Excel workbook (.xlsx)\", then drop in the new file.",
                "لا يمكن قراءة صيغة Excel هذه (.xlsb). افتحه في Excel واختر «حفظ باسم» بصيغة (.xlsx) ثم ضع الملف الجديد.");
        put("numbers", "C'est un fichier Numbers (Mac). Ouvrez-le dans Numbers, choisissez Fichier › Exporter vers › Excel, puis déposez le fichier obtenu.",
                "This is a Numbers file (Mac). Open it in Numbers, choose File › Export To › Excel, then drop in the file you get.",
                "هذا ملف Numbers (ماك). افتحه في Numbers واختر ملف › تصدير إلى › Excel ثم ضع الملف الناتج.");
        put("archive", "C'est un dossier compressé (.zip). Ouvrez-le d'un double-clic, puis déposez ici le fichier qui se trouve à l'intérieur.",
                "This is a zipped folder. Double-click it to open it, then drop in the file that is inside.",
                "هذا مجلد مضغوط (.zip). افتحه بنقرة مزدوجة ثم ضع هنا الملف الموجود بداخله.");
        put("noTable", "Aucun tableau n'a été trouvé dans ce document. La liste doit être dans un tableau, avec une ligne par personne.",
                "No table was found in this document. The list has to be in a table, one line per person.",
                "لم يتم العثور على جدول في هذا المستند. يجب أن تكون القائمة في جدول، سطر لكل شخص.");
        put("noLines", "Vocaldent n'a trouvé que des titres dans ce fichier, aucune ligne à importer.",
                "Vocaldent found only titles in this file, no line to import.",
                "لم يجد Vocaldent في هذا الملف سوى العناوين، ولا يوجد سطر للاستيراد.");
        put("notAllowed", "Votre compte ne permet pas d'importer cette liste. Demandez au responsable du cabinet.",
                "Your account cannot import this list. Ask the person who runs the clinic.",
                "حسابك لا يسمح باستيراد هذه القائمة. اسأل مسؤول العيادة.");
        put("running", "Un import est déjà en cours dans votre cabinet. Attendez qu'il se termine.",
                "An import is already running in your clinic. Wait for it to finish.",
                "هناك عملية استيراد جارية في عيادتك. انتظر حتى تنتهي.");
        put("nothingToImport", "Il n'y a aucune ligne à importer.", "There is no line to import.", "لا يوجد أي سطر للاستيراد.");
        put("cannotUndo", "Cet import ne peut plus être retiré.", "This import can no longer be taken out.", "لم يعد من الممكن إلغاء هذا الاستيراد.");
        put("undoOthers", "Seule la personne qui a fait cet import, ou le responsable du cabinet, peut le retirer.",
                "Only the person who made this import, or the clinic's manager, can undo it.",
                "لا يمكن إلغاء هذا الاستيراد إلا من قام به أو مسؤول العيادة.");

        // A line that cannot be recorded.
        put("nameMissing", "Il manque le nom", "The name is missing", "الاسم ناقص");
        put("missing", "Il manque : {0}", "Missing: {0}", "ناقص: {0}");
        put("dateUnreadable", "La date « {0} » n'est pas comprise. Écrivez-la comme 25/03/2026", "The date \"{0}\" is not understood. Write it like 25/03/2026",
                "التاريخ «{0}» غير مفهوم. اكتبه هكذا 25/03/2026");
        put("timeUnreadable", "L'heure « {0} » n'est pas comprise. Écrivez-la comme 14:30", "The time \"{0}\" is not understood. Write it like 14:30",
                "الساعة «{0}» غير مفهومة. اكتبها هكذا 14:30");
        put("numberUnreadable", "« {0} » n'est pas un nombre. Écrivez seulement le chiffre, comme 300", "\"{0}\" is not a number. Write only the figure, like 300",
                "«{0}» ليس رقمًا. اكتب الرقم فقط، مثل 300");
        put("patientNotFound", "Ce patient n'est pas dans Vocaldent", "This patient is not in Vocaldent", "هذا المريض غير موجود في Vocaldent");
        put("patientAmbiguous", "Plusieurs patients portent ce nom ({0}). Écrivez le numéro de dossier du bon patient", "Several patients have this name ({0}). Write the file number of the right one",
                "عدة مرضى يحملون هذا الاسم ({0}). اكتب رقم ملف المريض المقصود");
        put("notSaved", "Cette ligne n'a pas pu être enregistrée", "This line could not be saved", "تعذر حفظ هذا السطر");

        // Already there.
        put("already", "Déjà dans Vocaldent", "Already in Vocaldent", "موجود بالفعل في Vocaldent");
        put("alreadyArchived", "Déjà dans Vocaldent, parmi les patients supprimés", "Already in Vocaldent, among the deleted patients", "موجود بالفعل في Vocaldent ضمن المرضى المحذوفين");
        put("sameLine", "En double : identique à la ligne {0}", "Repeated: same as line {0}", "مكرر: مطابق للسطر {0}");
        put("priceDiffers", "Déjà dans vos tarifs à {0} ; le fichier dit {1}", "Already in your price list at {0}; the file says {1}", "موجود في أسعارك بـ {0}، والملف يقول {1}");
        put("priceChanges", "Le tarif passera de {0} à {1}", "The price will go from {0} to {1}", "سيتغير السعر من {0} إلى {1}");

        // Recorded, with something left out or worth a look.
        put("birthDropped", "Date de naissance « {0} » non comprise : laissée vide", "Date of birth \"{0}\" not understood: left empty", "تاريخ الميلاد «{0}» غير مفهوم: تُرك فارغًا");
        put("birthFuture", "Date de naissance dans le futur ({0}) : laissée vide", "Date of birth in the future ({0}): left empty", "تاريخ الميلاد في المستقبل ({0}): تُرك فارغًا");
        put("phoneDropped", "Téléphone « {0} » incorrect : laissé vide", "Phone \"{0}\" is not valid: left empty", "الهاتف «{0}» غير صحيح: تُرك فارغًا");
        put("phoneRounded", "Excel a abîmé ce numéro ({0}) : laissé vide. Dans Excel, mettez la colonne au format Texte ou Nombre, puis réessayez",
                "Excel damaged this number ({0}): left empty. In Excel, set the column to Text or Number, then try again",
                "أتلف Excel هذا الرقم ({0}): تُرك فارغًا. في Excel، اجعل العمود بصيغة نص أو رقم ثم أعد المحاولة");
        put("emailDropped", "E-mail « {0} » incorrect : laissé vide", "E-mail \"{0}\" is not valid: left empty", "البريد «{0}» غير صحيح: تُرك فارغًا");
        put("emailTaken", "E-mail déjà utilisé par {0} : laissé vide", "E-mail already used by {0}: left empty", "البريد مستعمل من طرف {0}: تُرك فارغًا");
        put("cinTaken", "CIN déjà utilisée par {0} : laissée vide", "ID number already used by {0}: left empty", "رقم البطاقة مستعمل من طرف {0}: تُرك فارغًا");
        put("codeTaken", "Numéro de dossier déjà pris : un nouveau sera donné", "File number already taken: a new one will be given", "رقم الملف مستعمل: سيُعطى رقم جديد");
        put("sexDropped", "Sexe « {0} » non compris : laissé vide", "Sex \"{0}\" not understood: left empty", "الجنس «{0}» غير مفهوم: تُرك فارغًا");
        put("oneName", "Un seul nom trouvé : le prénom est à compléter", "Only one name found: the first name is to be completed", "اسم واحد فقط: يجب إكمال الاسم الشخصي");
        put("namesake", "Un autre patient porte le même nom : vérifiez que ce n'est pas la même personne", "Another patient has the same name: check that it is not the same person", "مريض آخر يحمل نفس الاسم: تأكد من أنه ليس الشخص نفسه");
        put("tooLong", "« {0} » est trop long : le texte sera coupé", "\"{0}\" is too long: the text will be cut", "«{0}» طويل جدًا: سيتم اقتطاع النص");
        put("newPatient", "Une fiche patient sera créée", "A patient file will be created", "سيتم إنشاء ملف للمريض");
        put("practitionerUnknown", "Praticien « {0} » inconnu : rendez-vous sans praticien", "Practitioner \"{0}\" unknown: appointment without one", "الطبيب «{0}» غير معروف: موعد بدون طبيب");
        put("practitionerBusy", "Le praticien a déjà un rendez-vous à cette heure : importé sans praticien", "The practitioner already has an appointment at this time: imported without one",
                "لدى الطبيب موعد في هذا الوقت: سيُستورد بدون طبيب");
        put("durationDropped", "Durée « {0} » non comprise : durée habituelle", "Duration \"{0}\" not understood: usual duration", "المدة «{0}» غير مفهومة: المدة المعتادة");
        put("statusDropped", "État « {0} » non compris", "Status \"{0}\" not understood", "الحالة «{0}» غير مفهومة");
        put("codeChanged", "Code « {0} » déjà pris : un autre sera donné", "Code \"{0}\" already taken: another will be given", "الرمز «{0}» مستعمل: سيُعطى رمز آخر");
        put("numberDropped", "{0} « {1} » non compris : ignoré", "{0} \"{1}\" not understood: ignored", "{0} «{1}» غير مفهوم: تم تجاهله");
        put("noPurchasePrice", "Prix d'achat absent : mis à 0", "No purchase price: set to 0", "سعر الشراء غير موجود: وُضع 0");
        put("newSupplier", "Le fournisseur « {0} » sera créé", "The supplier \"{0}\" will be created", "سيتم إنشاء المورد «{0}»");

        // The templates.
        put("helpSheet", "Aide", "Help", "مساعدة");
        put("help1", "Écrivez une ligne par personne ou par élément dans la première feuille, sous les titres.", "Write one line per person or item in the first sheet, under the titles.", "اكتب سطرًا لكل شخص أو عنصر في الورقة الأولى تحت العناوين.");
        put("help2", "Les colonnes marquées d'une étoile (*) sont obligatoires. Laissez vide ce que vous ne savez pas.", "Columns marked with a star (*) are needed. Leave empty what you do not know.", "الأعمدة المعلمة بنجمة (*) ضرورية. اترك فارغًا ما لا تعرفه.");
        put("help3", "Enregistrez le fichier, puis déposez-le dans Vocaldent : Paramètres › Importer.", "Save the file, then drop it into Vocaldent: Settings › Import.", "احفظ الملف ثم ضعه في Vocaldent: الإعدادات › استيراد.");
        put("example", "Exemple", "Example", "مثال");
        put("why", "À corriger", "To fix", "للتصحيح");
        put("line", "Ligne", "Line", "السطر");
    }

    private ImportText() {
    }

    private static void put(String code, String fr, String en, String ar) {
        TEXTS.put(code, new String[] {fr, en, ar});
    }

    /** fr, en or ar; French for anything else. */
    public static String lang(String lang) {
        return "en".equals(lang) || "ar".equals(lang) ? lang : "fr";
    }

    public static String of(String lang, String code, Object... args) {
        String[] texts = TEXTS.get(code);
        if (texts == null) throw new IllegalArgumentException("No text for " + code);
        String text = texts["en".equals(lang) ? 1 : "ar".equals(lang) ? 2 : 0];
        for (int i = 0; i < args.length; i++) {
            String value = args[i] instanceof Column c ? c.label(lang) : String.valueOf(args[i]);
            text = text.replace("{" + i + "}", value.length() > 60 ? value.substring(0, 60) + "…" : value);
        }
        return text;
    }
}
