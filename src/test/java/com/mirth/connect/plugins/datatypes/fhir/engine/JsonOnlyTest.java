/*
 * This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0.
 * If a copy of the MPL was not distributed with this file, You can obtain one at
 * https://mozilla.org/MPL/2.0/.
 */

package com.mirth.connect.plugins.datatypes.fhir.engine;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import ca.uhn.fhir.rest.client.api.IHttpRequest;
import ca.uhn.fhir.rest.client.api.IHttpResponse;
import ca.uhn.fhir.rest.client.api.UrlSourceEnum;

/** The terminology server client asks for JSON only (tx.fhir.org answers XML only with an API token). */
public class JsonOnlyTest {

    private static final class Request implements IHttpRequest {
        final Map<String, List<String>> headers = new LinkedHashMap<>();

        @Override
        public void addHeader(String name, String value) {
            headers.computeIfAbsent(name, n -> new ArrayList<>()).add(value);
        }

        @Override
        public void removeHeaders(String name) {
            headers.remove(name);
        }

        @Override
        public Map<String, List<String>> getAllHeaders() {
            return headers;
        }

        @Override
        public IHttpResponse execute() {
            throw new UnsupportedOperationException();
        }

        @Override
        public String getRequestBodyFromStream() {
            return null;
        }

        @Override
        public String getUri() {
            return "https://tx.fhir.org/r4/metadata";
        }

        @Override
        public void setUri(String uri) {
        }

        @Override
        public String getHttpVerbName() {
            return "GET";
        }

        @Override
        public UrlSourceEnum getUrlSource() {
            return UrlSourceEnum.GENERATED;
        }

        @Override
        public void setUrlSource(UrlSourceEnum source) {
        }
    }

    @Test
    public void replacesTheAcceptHeaderByJsonOnly() {
        Request request = new Request();
        request.addHeader("Accept", "application/fhir+xml;q=1.0, application/fhir+json;q=1.0");
        new HapiFhirEngine.JsonOnly().interceptRequest(request);
        assertEquals(List.of(HapiFhirEngine.JsonOnly.ACCEPT), request.headers.get("Accept"));
    }
}
