package com.example.cardrecognition.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.cardrecognition.ui.theme.BrandGray

private val FieldShape = RoundedCornerShape(16.dp)

@Composable
fun AppOutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    trailingIcon: @Composable (() -> Unit)? = null
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        singleLine = singleLine,
        shape = FieldShape,
        textStyle = MaterialTheme.typography.bodyMedium,
        label = label?.let { text ->
            { Text(text = text, fontSize = 13.sp) }
        },
        placeholder = placeholder?.let { text ->
            { Text(text = text, fontSize = 13.sp) }
        },
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        trailingIcon = trailingIcon,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = BrandGray,
            unfocusedBorderColor = BrandGray.copy(alpha = 0.55f),
            disabledBorderColor = BrandGray.copy(alpha = 0.28f),
            focusedLabelColor = BrandGray,
            unfocusedLabelColor = BrandGray.copy(alpha = 0.78f),
            cursorColor = BrandGray
        )
    )
}
