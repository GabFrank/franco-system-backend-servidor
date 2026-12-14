package com.franco.dev.convenio;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Lista blanca de la red de convenios (#746): solo los métodos de resolver con esta anotación se pueden
 * llamar con la clave técnica de una empresa par. Cualquier otro lo rechaza {@link ConvenioParAspect}.
 * Las operaciones de administración (empresas, claves, bandeja) NO la llevan.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ConvenioPar {
}
