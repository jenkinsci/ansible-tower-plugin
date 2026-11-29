package org.jenkinsci.plugins.ansible_tower.util;

import java.util.Properties;
import java.util.Dictionary;
import java.lang.reflect.Method;
import hudson.Extension;
import org.jenkinsci.plugins.scriptsecurity.sandbox.whitelists.AbstractWhitelist;

/** Pipeline result with narrowly allowed reads, retaining the legacy Properties API. */
public final class TowerStepResult extends Properties {
    private static final long serialVersionUID = 1L;

    @Extension
    public static final class ReadWhitelist extends AbstractWhitelist {
        @Override
        public boolean permitsMethod(Method method, Object receiver, Object[] args) {
            // Groovy canonicalizes Properties.get to Dictionary.get, even when
            // overridden. Scope that signature to this result type, never globally.
            return receiver instanceof TowerStepResult
                && ((method.getDeclaringClass() == Dictionary.class && method.getName().equals("get"))
                    || (method.getDeclaringClass() == Properties.class && method.getName().equals("getProperty")));
        }
    }
}
