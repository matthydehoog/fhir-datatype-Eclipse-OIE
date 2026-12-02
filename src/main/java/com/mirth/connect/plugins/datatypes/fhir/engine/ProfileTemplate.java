/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
 * If a copy of the MPL was not distributed with this file, You can obtain one at
 * https://mozilla.org/MPL/2.0/.
 */

package com.mirth.connect.plugins.datatypes.fhir.engine;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseEnumeration;
import org.hl7.fhir.instance.model.api.IBaseExtension;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IPrimitiveType;

import ca.uhn.fhir.context.BaseRuntimeChildDefinition;
import ca.uhn.fhir.context.BaseRuntimeElementCompositeDefinition;
import ca.uhn.fhir.context.BaseRuntimeElementDefinition;
import ca.uhn.fhir.context.FhirContext;

/**
 * A skeleton resource built from the snapshot of a profile, for the transformer's template: what
 * the profile requires is there, so the template editor shows it.
 *
 * <ul>
 * <li>Elements with min 1 or more, and elements with a fixed or pattern value, below an element that
 * is in the template.</li>
 * <li>Slices with min 1 or more, one repetition each, with the slice's own fixed or pattern value
 * (such as the system of a BSN identifier); for an extension slice the url of its definition.</li>
 * <li>Where the profile prescribes no value, a placeholder of the right type: the element name for
 * text, 2000-01-01 for a date, the first code of a required code list, and so on. A data type the
 * profile says nothing more about gets its usual parts (an Identifier a system and value, a
 * CodeableConcept a coding), so it is not empty.</li>
 * <li>The profile in meta.profile.</li>
 * </ul>
 *
 * Not included: contained and inline resources, narratives, and constraints that live in the
 * profile of a data type rather than in this snapshot (such as the extensions nl-core requires on
 * given names).
 */
final class ProfileTemplate {

    /** Elements left out of the template whatever the profile says. */
    private static final Set<String> SKIP_ELEMENTS = Set.of("id", "meta", "implicitRules", "language", "text", "contained");
    /** Types the template does not create. */
    private static final Set<String> SKIP_TYPES = Set.of("Resource", "DomainResource", "Narrative", "xhtml");

    /** The parts a data type gets when the profile prescribes none, so the template shows it. */
    private static final Map<String, List<String>> USUAL_PARTS = new HashMap<>();

    static {
        USUAL_PARTS.put("Identifier", List.of("system", "value"));
        USUAL_PARTS.put("CodeableConcept", List.of("coding"));
        USUAL_PARTS.put("CodeableReference", List.of("concept"));
        USUAL_PARTS.put("Coding", List.of("system", "code"));
        USUAL_PARTS.put("Reference", List.of("reference"));
        USUAL_PARTS.put("HumanName", List.of("family"));
        for (String quantity : List.of("Quantity", "SimpleQuantity", "Age", "Duration", "Distance", "Count")) {
            USUAL_PARTS.put(quantity, List.of("value", "unit"));
        }
        USUAL_PARTS.put("Period", List.of("start"));
        USUAL_PARTS.put("ContactPoint", List.of("system", "value"));
        USUAL_PARTS.put("Address", List.of("city"));
        USUAL_PARTS.put("Attachment", List.of("contentType"));
        USUAL_PARTS.put("Money", List.of("value", "currency"));
        USUAL_PARTS.put("Range", List.of("low"));
        USUAL_PARTS.put("Ratio", List.of("numerator", "denominator"));
        USUAL_PARTS.put("Annotation", List.of("text"));
    }

    private static final int MAX_DEPTH = 12;

    /** An element of the snapshot, read by reflection so R4, R4B and R5 work alike. */
    private static final class Element {
        String id;
        String name; // last part of the id without the slice name, e.g. identifier or value[x]
        String sliceName;
        int min;
        String max;
        boolean contentReference;
        IBase value; // fixed[x] or pattern[x]
        final List<String> types = new ArrayList<>();
        final List<String> typeProfiles = new ArrayList<>();
    }

    private final FhirContext ctx;
    /** Profiles with snapshot by URL, for the definitions of extensions. */
    private final Function<String, IBaseResource> definitions;
    private final Map<String, List<Element>> children = new LinkedHashMap<>();

    private ProfileTemplate(FhirContext ctx, Function<String, IBaseResource> definitions) {
        this.ctx = ctx;
        this.definitions = definitions;
    }

    /**
     * @param definitions looks up a profile with its snapshot by URL (for extension definitions);
     *            throws when it is not known
     */
    static IBaseResource build(FhirContext ctx, String url, IBaseResource structureDefinition, Function<String, IBaseResource> definitions)
            throws ReflectiveOperationException {
        String type = (String) ProfileValues.call(structureDefinition, "getType");
        if (type == null || !ctx.getResourceTypes().contains(type)) {
            throw new IllegalStateException("Profile " + url + " is not a profile of a resource (type " + type + ").");
        }
        ProfileTemplate template = new ProfileTemplate(ctx, definitions);
        template.read(structureDefinition);
        IBaseResource resource = ctx.getResourceDefinition(type).newInstance();
        template.fill(resource, type, 0);
        resource.getMeta().addProfile(url);
        return resource;
    }

    // ------------------------------------------------------------------ snapshot

    private void read(IBaseResource structureDefinition) throws ReflectiveOperationException {
        Object snapshot = ProfileValues.call(structureDefinition, "getSnapshot");
        List<?> elements = snapshot == null ? Collections.emptyList() : (List<?>) ProfileValues.call(snapshot, "getElement");
        for (Object e : elements) {
            Element element = new Element();
            element.id = (String) ProfileValues.call(e, "getId");
            if (element.id == null) {
                element.id = (String) ProfileValues.call(e, "getPath");
            }
            int dot = element.id.lastIndexOf('.');
            if (dot < 0) {
                continue; // the resource itself
            }
            String last = element.id.substring(dot + 1);
            int colon = last.indexOf(':');
            element.name = colon < 0 ? last : last.substring(0, colon);
            element.sliceName = colon < 0 ? null : last.substring(colon + 1);
            element.min = (Integer) ProfileValues.call(e, "getMin");
            element.max = (String) ProfileValues.call(e, "getMax");
            element.contentReference = Boolean.TRUE.equals(ProfileValues.call(e, "hasContentReference"));
            if (Boolean.TRUE.equals(ProfileValues.call(e, "hasFixed"))) {
                element.value = (IBase) ProfileValues.call(e, "getFixed");
            } else if (Boolean.TRUE.equals(ProfileValues.call(e, "hasPattern"))) {
                element.value = (IBase) ProfileValues.call(e, "getPattern");
            }
            for (Object typeRef : (List<?>) ProfileValues.call(e, "getType")) {
                String code = (String) ProfileValues.call(typeRef, "getCode");
                if (code != null) {
                    element.types.add(code);
                }
                for (Object profile : (List<?>) ProfileValues.call(typeRef, "getProfile")) {
                    Object value = ProfileValues.call(profile, "getValue");
                    if (value != null) {
                        element.typeProfiles.add(value.toString());
                    }
                }
            }
            children.computeIfAbsent(element.id.substring(0, dot), k -> new ArrayList<>()).add(element);
        }
    }

    // ------------------------------------------------------------------ building

    /** Adds what the profile requires below the element with this id to {@code target}. */
    private void fill(IBase target, String id, int depth) throws ReflectiveOperationException {
        if (depth > MAX_DEPTH) {
            return;
        }
        List<Element> elements = children.getOrDefault(id, Collections.emptyList());
        for (Element element : elements) {
            if (element.sliceName != null || SKIP_ELEMENTS.contains(element.name) || "0".equals(element.max) || element.contentReference) {
                continue;
            }
            int created = 0;
            if (!element.name.endsWith("[x]")) { // the slices of a choice are its types, handled in add()
                for (Element slice : elements) {
                    if (slice.sliceName != null && slice.name.equals(element.name) && slice.min > 0 && !"0".equals(slice.max)) {
                        if (add(target, element, slice, depth)) {
                            created++;
                        }
                    }
                }
            }
            boolean extension = element.name.equals("extension") || element.name.equals("modifierExtension");
            if (created == 0 && !extension && (element.min > 0 || element.value != null) && !present(target, element)) {
                add(target, element, element, depth);
            }
        }
    }

    /**
     * Adds one repetition of {@code base} to {@code target}, with the value and children of
     * {@code element} (the base itself, or one of its slices).
     */
    private boolean add(IBase target, Element base, Element element, int depth) throws ReflectiveOperationException {
        BaseRuntimeElementCompositeDefinition<?> definition = composite(target);
        IBase fixed = element.value != null ? element.value : base.value;
        String type = fixed != null ? fixed.fhirType() : firstType(element, base);
        if (definition == null || type == null || SKIP_TYPES.contains(type) || ctx.getResourceTypes().contains(type)) {
            return false;
        }
        String name = childName(base.name, type);
        BaseRuntimeChildDefinition child = definition.getChildByName(name);
        if (child == null) {
            return false;
        }
        IBase value;
        if (fixed != null) {
            value = ProfileValues.valueFor(child, name, fixed);
        } else {
            BaseRuntimeElementDefinition<?> valueDefinition = child.getChildByName(name);
            if (valueDefinition == null) {
                return false;
            }
            value = valueDefinition.newInstance(child.getInstanceConstructorArguments());
            if (value instanceof IPrimitiveType && !placeholder((IPrimitiveType<?>) value, base.name)) {
                return false;
            }
        }
        if (!(value instanceof IPrimitiveType)) {
            fill(value, element.id, depth + 1);
            if (base.name.endsWith("[x]")) {
                fill(value, base.id + ":" + name, depth + 1); // a type slice, e.g. value[x]:valueQuantity
            }
            if (value instanceof IBaseExtension) {
                extension((IBaseExtension<?, ?>) value, element, depth + 1);
                if (value.isEmpty()) {
                    return false; // HAPI would drop an extension with only a url
                }
            } else {
                usualParts(value, depth + 1);
            }
        }
        child.getMutator().addValue(target, value);
        return true;
    }

    /**
     * The url and content of an extension. The url comes from the type profile of the slice (an
     * extension defined elsewhere, whose definition then gives its content) or from a fixed url in
     * this snapshot (a sub-extension of a complex extension). An extension needs a value or
     * sub-extensions: when nothing is required, the value of its first type, or else its first
     * sub-extension.
     */
    private void extension(IBaseExtension<?, ?> extension, Element element, int depth) throws ReflectiveOperationException {
        if (depth > MAX_DEPTH) {
            return;
        }
        ProfileTemplate definition = this;
        String id = element.id;
        if (!element.typeProfiles.isEmpty()) {
            String url = element.typeProfiles.get(0);
            extension.setUrl(url);
            try {
                definition = new ProfileTemplate(ctx, definitions);
                definition.read(definitions.apply(url));
                id = "Extension";
            } catch (RuntimeException e) {
                return; // an unknown extension definition: the validator reports it
            }
        } else {
            String url = fixedText(id + ".url");
            if (url != null) {
                extension.setUrl(url);
            }
        }
        definition.fill(extension, id, depth);
        if (extension.getValue() != null && !extension.getValue().isEmpty() || !extension.getExtension().isEmpty()) {
            return;
        }
        for (Element child : definition.children.getOrDefault(id, Collections.emptyList())) {
            if (child.sliceName == null && child.name.equals("value[x]") && !"0".equals(child.max)) {
                if (definition.add(extension, child, child, depth)) {
                    return;
                }
            }
        }
        for (Element child : definition.children.getOrDefault(id, Collections.emptyList())) {
            if (child.sliceName != null && child.name.equals("extension") && !"0".equals(child.max)) {
                Element base = definition.base(id, "extension");
                if (base != null && definition.add(extension, base, child, depth)) {
                    return;
                }
            }
        }
    }

    /** The unsliced element with this name below the element with this id. */
    private Element base(String id, String name) {
        for (Element e : children.getOrDefault(id, Collections.emptyList())) {
            if (e.sliceName == null && e.name.equals(name)) {
                return e;
            }
        }
        return null;
    }

    /** The fixed value of the element with this id as text, or null. */
    private String fixedText(String id) {
        int dot = id.lastIndexOf('.');
        for (Element e : children.getOrDefault(id.substring(0, dot), Collections.emptyList())) {
            if (e.id.equals(id) && e.value instanceof IPrimitiveType) {
                return ((IPrimitiveType<?>) e.value).getValueAsString();
            }
        }
        return null;
    }

    /** Whether the target already has a value for this element (from a pattern, for example). */
    private boolean present(IBase target, Element element) {
        BaseRuntimeElementCompositeDefinition<?> definition = composite(target);
        if (definition == null) {
            return false;
        }
        String type = element.value != null ? element.value.fhirType() : firstType(element, element);
        BaseRuntimeChildDefinition child = definition.getChildByName(type == null ? element.name : childName(element.name, type));
        return child != null && !child.getAccessor().getValues(target).isEmpty();
    }

    /** The usual parts of a data type that are still missing, so it shows in the template. */
    private void usualParts(IBase value, int depth) throws ReflectiveOperationException {
        BaseRuntimeElementCompositeDefinition<?> definition = composite(value);
        if (definition == null || depth > MAX_DEPTH) {
            return;
        }
        List<String> names = USUAL_PARTS.get(value.fhirType());
        if (names == null) {
            if (!value.isEmpty()) {
                return;
            }
            names = firstPrimitive(definition);
        }
        for (String name : names) {
            BaseRuntimeChildDefinition child = definition.getChildByName(name);
            if (child == null || !child.getAccessor().getValues(value).isEmpty()) {
                continue;
            }
            BaseRuntimeElementDefinition<?> partDefinition = child.getChildByName(name);
            if (partDefinition == null) {
                continue;
            }
            IBase part = partDefinition.newInstance(child.getInstanceConstructorArguments());
            if (part instanceof IPrimitiveType) {
                if (!placeholder((IPrimitiveType<?>) part, name)) {
                    continue;
                }
            } else {
                usualParts(part, depth + 1);
            }
            if (!part.isEmpty()) {
                child.getMutator().addValue(value, part);
            }
        }
    }

    /** The first text-like part of a type the template knows nothing about, so it is not empty. */
    private static List<String> firstPrimitive(BaseRuntimeElementCompositeDefinition<?> definition) {
        for (BaseRuntimeChildDefinition child : definition.getChildren()) {
            String name = child.getElementName();
            if (name.equals("id") || name.endsWith("xtension") || name.endsWith("[x]")) {
                continue;
            }
            BaseRuntimeElementDefinition<?> d = child.getChildByName(name);
            if (d != null && d.getChildType() == BaseRuntimeElementDefinition.ChildTypeEnum.PRIMITIVE_DATATYPE) {
                return List.of(name);
            }
        }
        return List.of();
    }

    // ------------------------------------------------------------------ placeholders

    /** A placeholder of the right type; false when there is none (such as XHTML). */
    static boolean placeholder(IPrimitiveType<?> value, String name) throws ReflectiveOperationException {
        if (value instanceof IBaseEnumeration) {
            String code = firstCode(value);
            if (code == null) {
                return false;
            }
            value.setValueAsString(code);
            return true;
        }
        switch (value.fhirType()) {
            case "boolean":
                value.setValueAsString("true");
                return true;
            case "integer":
            case "integer64":
            case "positiveInt":
            case "unsignedInt":
                value.setValueAsString("1");
                return true;
            case "decimal":
                value.setValueAsString("1.0");
                return true;
            case "date":
                value.setValueAsString("2000-01-01");
                return true;
            case "dateTime":
            case "instant":
                value.setValueAsString("2000-01-01T00:00:00+00:00");
                return true;
            case "time":
                value.setValueAsString("00:00:00");
                return true;
            case "base64Binary":
                value.setValueAsString("AA==");
                return true;
            case "uri":
            case "url":
            case "canonical":
                value.setValueAsString("http://example.org/" + name);
                return true;
            case "oid":
                value.setValueAsString("urn:oid:1.2.3");
                return true;
            case "uuid":
                value.setValueAsString("urn:uuid:00000000-0000-0000-0000-000000000000");
                return true;
            case "xhtml":
                return false;
            default: // string, markdown, code, id
                value.setValueAsString(name);
                return true;
        }
    }

    /** The first code of a code list HAPI models as a Java enum (a required binding). */
    private static String firstCode(IPrimitiveType<?> enumeration) throws ReflectiveOperationException {
        Object factory = ProfileValues.call(enumeration, "getEnumFactory");
        if (factory == null) {
            return null;
        }
        for (Method method : factory.getClass().getMethods()) {
            Class<?> type = method.getReturnType();
            if (method.getName().equals("fromCode") && type.isEnum()) {
                for (Object constant : type.getEnumConstants()) {
                    if (!"NULL".equals(((Enum<?>) constant).name())) {
                        return (String) constant.getClass().getMethod("toCode").invoke(constant);
                    }
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ helpers

    private BaseRuntimeElementCompositeDefinition<?> composite(IBase value) {
        BaseRuntimeElementDefinition<?> definition = value instanceof IBaseResource ? ctx.getResourceDefinition((IBaseResource) value)
                : ctx.getElementDefinition(value.getClass());
        return definition instanceof BaseRuntimeElementCompositeDefinition ? (BaseRuntimeElementCompositeDefinition<?>) definition : null;
    }

    private static String firstType(Element element, Element base) {
        List<String> types = !element.types.isEmpty() ? element.types : base.types;
        return types.isEmpty() ? null : types.get(0);
    }

    /** value[x] with type Quantity is valueQuantity; other names stay. */
    private static String childName(String name, String type) {
        if (!name.endsWith("[x]")) {
            return name;
        }
        return name.substring(0, name.length() - 3) + Character.toUpperCase(type.charAt(0)) + type.substring(1);
    }
}
