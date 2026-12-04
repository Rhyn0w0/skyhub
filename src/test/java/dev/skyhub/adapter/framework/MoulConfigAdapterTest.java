package dev.skyhub.adapter.framework;

import org.junit.jupiter.api.Test;

import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class MoulConfigAdapterTest {

    @SuppressWarnings("unused")
    static class LegacySliderEditor {
        float minValue = 0.5f;
        float maxValue = 5.0f;
        float minStep = 0.25f;
    }

    @SuppressWarnings("unused")
    static class FakeSliderComponent {
        private final float minValue;
        private final float maxValue;
        private final float minStep;

        FakeSliderComponent(float minValue, float maxValue, float minStep) {
            this.minValue = minValue;
            this.maxValue = maxValue;
            this.minStep = minStep;
        }

        public float getMinValue() { return minValue; }
        public float getMaxValue() { return maxValue; }
        public float getMinStep() { return minStep; }
    }

    @SuppressWarnings("unused")
    static class FakeWrapperComponent {
        private final Object child;

        FakeWrapperComponent(Object child) {
            this.child = child;
        }

        public <T> T foldRecursive(T initial, BiFunction<Object, T, T> visitor) {
            T acc = visitor.apply(this, initial);
            return visitor.apply(child, acc);
        }
    }

    @SuppressWarnings("unused")
    static class ModernComponentSliderEditor {
        private final Object component;

        ModernComponentSliderEditor(Object component) {
            this.component = component;
        }

        public Object getDelegate() {
            return component;
        }
    }

    @Test
    void findsSliderSourceOnLegacyDirectFieldEditor() {
        LegacySliderEditor legacy = new LegacySliderEditor();
        Object source = MoulConfigAdapter.findSliderSource(legacy);
        assertSame(legacy, source);
    }

    @Test
    void findsSliderSourceInsideWrappedComponentEditor() {
        FakeSliderComponent slider = new FakeSliderComponent(1.0f, 20.0f, 0.5f);
        ModernComponentSliderEditor modern = new ModernComponentSliderEditor(new FakeWrapperComponent(slider));
        Object source = MoulConfigAdapter.findSliderSource(modern);
        assertSame(slider, source);
    }
}
