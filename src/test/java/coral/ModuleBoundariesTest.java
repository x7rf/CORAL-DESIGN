package coral;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * NFR-06: detection, patch generation (repair), validation (sandbox) and deployment are separate modules, and how
 * CORAL asks Gemini for a patch is decided inside coral.repair only. The other modules may read repair's records
 * (Patches, Diagnoses) but never its model, prompts or client. Known coupling that remains, and is allowed here:
 * sandbox and deployment call each other (validation builds the release that deployment installs, D-03), and
 * both read patch records.
 */
@AnalyzeClasses(packages = "coral", importOptions = ImportOption.DoNotIncludeTests.class)
class ModuleBoundariesTest {

    @ArchTest
    static final ArchRule onlyRepairTalksToAnAiService = noClasses()
            .that().resideOutsideOfPackage("coral.repair..")
            .should().dependOnClassesThat().resideInAnyPackage("com.google.genai..")
            .because("CON-03 and NFR-06: GeminiClient in coral.repair is the only AI client");

    /** coral.config wires the worker's stages to RepairService.analyze and generatePatch: the module's entry points. */
    @ArchTest
    static final ArchRule patchPromptsAndModelsStayInRepair = noClasses()
            .that().resideOutsideOfPackages("coral.repair..", "coral.config..")
            .should().dependOnClassesThat().haveFullyQualifiedName("coral.repair.GeminiClient")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("coral.repair.RepairModel")
            .orShould().dependOnClassesThat().haveFullyQualifiedName("coral.repair.RepairService")
            .because("changing how CORAL asks Gemini for a patch must touch coral.repair only (NFR-06)");

    @ArchTest
    static final ArchRule detectionStandsAlone = noClasses()
            .that().resideInAPackage("coral.detection..")
            .should().dependOnClassesThat().resideInAnyPackage("coral.repair..", "coral.sandbox..", "coral.deployment..", "coral.web..")
            .because("detection opens cycles from evidence and never depends on later stages");

    @ArchTest
    static final ArchRule repairDoesNotDeploy = noClasses()
            .that().resideInAPackage("coral.repair..")
            .should().dependOnClassesThat().resideInAnyPackage("coral.deployment..", "coral.web..")
            .because("patch generation never deploys; deployment happens only after validation and approval");

    @ArchTest
    static final ArchRule nothingButTheUiUsesTheUi = noClasses()
            .that().resideOutsideOfPackage("coral.web..")
            .should().dependOnClassesThat().resideInAPackage("coral.web..")
            .because("the operator interface sits on top of the modules, not inside them");
}
