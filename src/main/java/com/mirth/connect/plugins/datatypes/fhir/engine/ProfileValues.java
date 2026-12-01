/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
 * If a copy of the MPL was not distributed with this file, You can obtain one at
 * https://mozilla.org/MPL/2.0/.
 */

package com.mirth.connect.plugins.datatypes.fhir.engine;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.hl7.fhir.instance.model.api.IBase;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.hl7.fhir.instance.model.api.IPrimitiveType;

import ca.uhn.fhir.context.BaseRuntimeChildDefinition;
import ca.uhn.fhir.context.BaseRuntimeElementCompositeDefinition;
import ca.uhn.fhir.context.BaseRuntimeElementDefinition;
import ca.uhn.fhir.context.FhirContext;

/**
 * The fixed and pattern values of a profile (fixed[x] and pattern[x] in its snapshot), and filling
 * them into a resource where they are missing.
 *
 * <ul>
 * <li>A value is only filled in where its parent exists: Patient.identifier.system goes into every
 * identifier the message has, but no identifier is created for it.</li>
 * <li>An element that is present is never changed, also when it differs from the profile: the
 * validator reports that.</li>
 * <li>Elements inside a slice (an id with ':', such as Patient.identifier:bsn.system) are skipped:
 * which repetition belongs to a slice depends on its discriminator, which a missing value cannot
 * satisfy.</li>
 * </ul>
 *
 * Works on the R4, R4B and R5 model classes alike (by name, through reflection and HAPI's runtime
 * definitions), so the same code serves every FHIR version.
 */
final class ProfileValues {

    /** One fixed or pattern value: {@code name} (e.g. system, value[x]) under {@code parentPath}. */
    private static final class Rule {
        final String parentPath;
        final String name;
        final IBase value;

        Rule(String parentPath, String name, IBase value) {
            this.parentPath = parentPath;
            this.name = name;
            this.value = value;
        }
    }

    private final String url;
    private final String type;
    private final List<Rule> rules;

    private ProfileValues(String url, String type, List<Rule> rules) {
        this.url = url;
        this.type = type;
        this.rules = rules;
    }

    /** Reads the rules from a StructureDefinition with a snapshot. */
    static ProfileValues of(String url, IBaseResource structureDefinition) throws ReflectiveOperationException {
        String type = (String) call(structureDefinition, "getType");
        Object snapshot = call(structureDefinition, "getSnapshot");
        List<?> elements = snapshot == null ? Collections.emptyList() : (List<?>) call(snapshot, "getElement");
        List<Rule> rules = new ArrayList<>();
        for (Object element : elements) {
            String path = (String) call(element, "getPath");
            String id = (String) call(element, "getId");
            if (path == null || (id != null && id.contains(":"))) {
                continue; // a slice (or an element inside one)
            }
            IBase value = null;
            if (Boolean.TRUE.equals(call(element, "hasFixed"))) {
                value = (IBase) call(element, "getFixed");
            } else if (Boolean.TRUE.equals(call(element, "hasPattern"))) {
                value = (IBase) call(element, "getPattern");
            }
            if (value == null) {
                continue;
            }
            int dot = path.lastIndexOf('.');
            String parent = dot < 0 ? "" : path.substring(0, dot);
            if (parent.isEmpty() || parent.contains("[x]")) {
                continue; // the resource itself, or below a choice element the terser cannot follow
            }
            rules.add(new Rule(parent, path.substring(dot + 1), value));
        }
        return new ProfileValues(url, type, rules);
    }

    /** How many fixed and pattern values the profile has outside slices; for tests. */
    int size() {
        return rules.size();
    }

    /** Fills the missing values into the resource. */
    void fill(FhirContext ctx, IBaseResource resource) throws ReflectiveOperationException {
        if (type != null && !type.equals(resource.fhirType())) {
            throw new IllegalStateException("Profile " + url + " is for " + type + " resources, but the message is a " + resource.fhirType() + ".");
        }
        for (Rule rule : rules) {
            for (IBase parent : parents(ctx, resource, rule.parentPath)) {
                fill(ctx, parent, rule);
            }
        }
    }

    private static List<IBase> parents(FhirContext ctx, IBaseResource resource, String path) {
        if (path.equals(resource.fhirType())) {
            return Collections.singletonList(resource);
        }
        return ctx.newTerser().getValues(resource, path);
    }

    private static void fill(FhirContext ctx, IBase parent, Rule rule) throws ReflectiveOperationException {
        BaseRuntimeElementDefinition<?> definition = ctx.getElementDefinition(parent.getClass());
        if (!(definition instanceof BaseRuntimeElementCompositeDefinition)) {
            return;
        }
        String name = rule.name;
        if (name.endsWith("[x]")) {
            String valueType = rule.value.fhirType();
            name = name.substring(0, name.length() - 3) + Character.toUpperCase(valueType.charAt(0)) + valueType.substring(1);
        }
        BaseRuntimeChildDefinition child = ((BaseRuntimeElementCompositeDefinition<?>) definition).getChildByName(name);
        if (child == null || !child.getAccessor().getValues(parent).isEmpty()) {
            return; // not an element of this type, or already there: never overwritten
        }
        child.getMutator().addValue(parent, valueFor(child, name, rule.value));
    }

    /**
     * A copy of the value as the element's own type. A primitive is made anew from its text: the
     * profile has, for example, a CodeType where the element is an Enumeration (Identifier.use).
     */
    private static IBase valueFor(BaseRuntimeChildDefinition child, String name, IBase value) throws ReflectiveOperationException {
        if (value instanceof IPrimitiveType) {
            BaseRuntimeElementDefinition<?> target = child.getChildByName(name);
            if (target != null) {
                IBase created = target.newInstance(child.getInstanceConstructorArguments());
                if (created instanceof IPrimitiveType) {
                    ((IPrimitiveType<?>) created).setValueAsString(((IPrimitiveType<?>) value).getValueAsString());
                    return created;
                }
            }
        }
        return (IBase) call(value, "copy");
    }

    private static Object call(Object target, String method) throws ReflectiveOperationException {
        Method m = target.getClass().getMethod(method);
        return m.invoke(target);
    }
}
