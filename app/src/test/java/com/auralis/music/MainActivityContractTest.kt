package com.auralis.music

import android.os.Bundle
import androidx.activity.ComponentActivity
import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainActivityContractTest {

    @Test
    fun mainActivity_usesExpectedPackageAndClassName() {
        assertEquals("com.auralis.music", MainActivity::class.java.`package`?.name)
        assertEquals("MainActivity", MainActivity::class.java.simpleName)
    }

    @Test
    fun mainActivity_extendsComponentActivity() {
        assertTrue(ComponentActivity::class.java.isAssignableFrom(MainActivity::class.java))
    }

    @Test
    fun mainActivity_isPublicConcreteWithNoArgConstructor() {
        val modifiers = MainActivity::class.java.modifiers
        assertTrue(Modifier.isPublic(modifiers))
        assertFalse(Modifier.isAbstract(modifiers))
        assertNotNull(MainActivity::class.java.getDeclaredConstructor())
    }

    @Test
    fun mainActivity_declaresOnCreateBundleLifecycleMethod() {
        val onCreate = MainActivity::class.java.getDeclaredMethod("onCreate", Bundle::class.java)
        assertNotNull(onCreate)
        assertTrue(Modifier.isProtected(onCreate.modifiers) || Modifier.isPublic(onCreate.modifiers))
    }
}
