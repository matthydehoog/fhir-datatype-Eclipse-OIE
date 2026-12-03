package org.openintegrationengine.plugins.websupport;

import com.mirth.connect.model.converters.IMessageSerializer;

/** Stands in for the Web Support plugin's serialize endpoint, which calls toXML directly. */
public final class WebSupportCaller {

    private WebSupportCaller() {
    }

    public static String toXML(IMessageSerializer serializer, String message) throws Exception {
        return serializer.toXML(message);
    }
}
